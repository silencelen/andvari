package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.ios.IosHostChoices
import io.silencelen.andvari.core.iphone.IphoneTrustModel
import io.silencelen.andvari.core.iphone.KitHold
import io.silencelen.andvari.hostile.World
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Modifier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The product origin the iPhone's model is given: its `/l` path is the app link. */
const val JOIN_BASE = "https://andvaripass.com"

/** What escaped the iPhone's main thread: on the phone, a crash. */
class Crashes {
    private val seen = ArrayList<Throwable>()

    fun add(t: Throwable) = synchronized(seen) { seen += t }

    fun none() = synchronized(seen) { assertTrue(seen.isEmpty(), "nothing escaped: $seen") }
}

/**
 * The iPhone app's copy at rest, as the iPhone's own restore case builds it: caches in memory that say they are durable
 * (the iPhone keeps them as SQLite files), so the engine treats them as a copy kept across locks. No file is written and
 * none removed. [deleted] lists every cache the engine asked to delete. With [failNextClose] set, the next close of a
 * cache throws, once, as a file that cannot be closed would.
 */
class CopyAtRest : VaultCacheFiles {
    val caches = HashMap<String, VaultCache>()
    val deleted = ArrayList<String>()

    @Volatile var failNextClose: Boolean = false

    override fun open(fileName: String, userId: String): VaultCache = synchronized(this) {
        caches.getOrPut(fileName) {
            val inner = InMemoryVaultCache()
            object : VaultCache by inner {
                override val durable: Boolean get() = true

                override fun close() {
                    if (failNextClose) {
                        failNextClose = false
                        throw IllegalStateException("the copy could not be closed")
                    }
                    inner.close()
                }
            }
        }
    }

    override fun delete(fileName: String): Boolean = synchronized(this) {
        caches.remove(fileName)
        deleted += fileName
        true
    }

    fun copies(): List<VaultCache> = synchronized(this) { caches.values.toList() }
}

/** The content's records in memory, as the iPhone's own restore case builds them. */
class KeptRecords : KeptStorage {
    private val records = HashMap<String, InMemoryFillSnapshots>()
    private val blobs = HashMap<String, InMemoryBlobs>()

    override fun record(name: String): FillSnapshotStore = synchronized(this) { records.getOrPut(name) { InMemoryFillSnapshots() } }

    override fun blobs(name: String): BlobStore = synchronized(this) { blobs.getOrPut(name) { InMemoryBlobs() } }
}

/** The screen on show, which the step needs; a failure names what is on show instead. */
inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

/** A login the walks save: [name] and its password. */
fun login(name: String, password: String = "pw of $name") = LoginInput(name, "me", password, listOf("https://example.com"), "", "", false)

/**
 * The iPhone app over the REAL engine, against the real server in its test mode behind the hostile proxy of [world],
 * dialing as [tag]: the iPhone's screen model ([IphoneTrustModel]) over [EngineAppApi] over an [AppEngine] built as the
 * iPhone's seam builds it (`IosAppSeam`): the iPhone's platform, a store build, the first-launch wipe of an app under a
 * new id ([IosHostChoices.oldStores]), what a copy does after a restore of the server ([IosHostChoices.afterRestore],
 * unless a walk asks for another), the device's dialer over its own pin store, the server's test clock, and the engine's
 * own work dispatcher left at its default.
 *
 * **One main thread**, as the iPhone has: a single thread named `iphone-main` is the engine's `main` and the model's
 * scope, whose exception handler records what escapes it ([crashes]; on the phone, a crash). Every call of the model or
 * of the engine from a walk goes through [onMain]; an intent is launched through the model and joined off the main
 * thread, then drawn ([draw]), as Swift draws after every change.
 *
 * Left out, because only the iPhone has it and the JVM cannot run it: the Keychain and the Face ID key wrap (no key wrap
 * and no clocks are given, so quick unlock is unavailable), the namespace mover a followed server move needs, the
 * iPhone's own HTTP client (the JVM's, through the proxy, as every device of the harness dials) and its SQLite files (the
 * copy at rest is [CopyAtRest], the content's records [KeptRecords] with a save queue in memory). The event bell is
 * refused by the proxy, so the iPhone learns of a change only when it syncs: a walk syncs by hand. The polls the apps
 * run on a timer (a link's answers) are set out of reach.
 *
 * The join base is the product's ([JOIN_BASE]); the links the real engine makes name the base the test server gives,
 * which is not that `https://` host, so a walk opens a link by pasting it, never through the model's app-link door.
 */
class IphoneWalk(
    val world: World,
    val tag: String,
    afterRestore: AfterRestore = IosHostChoices.afterRestore,
    around: (EngineAppApi) -> AppApi = { it },
) : AutoCloseable {
    private val crypto = createCryptoProvider()
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "iphone-main").apply { isDaemon = true } }

    /** The iPhone's main thread. */
    val main: ExecutorCoroutineDispatcher = thread.asCoroutineDispatcher()

    val crashes = Crashes()

    /** The model's scope, on the main thread; what escapes it is a crash. */
    val scope = CoroutineScope(main + SupervisorJob() + CoroutineExceptionHandler { _, t -> crashes.add(t) })

    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val copyAtRest = CopyAtRest()
    val records = KeptRecords()

    val engine = AppEngine(
        platform = AppPlatform.IOS,
        deviceName = "iPhone $tag",
        transport = dialingTransport(state, world.server.httpFor(world.proxy.dial(tag)), AppPlatform.IOS),
        state = state,
        secure = secure,
        crypto = crypto,
        clock = world.server::now,
        baked = null,
        storeBuild = true,
        stores = IosHostChoices.oldStores,
        main = main,
        cacheFiles = copyAtRest,
        contentStores = ContentStores(crypto, records, InMemorySaveQueue()),
        afterRestore = afterRestore,
    )

    /** The engine itself; walks reach the model's [api] instead, unless a step is set-up no screen plays. */
    val engineApi = EngineAppApi(engine)

    /** What the model is built over: the engine, or a walk's wrapper of it. */
    val api: AppApi = around(engineApi)

    /** The monotonic clock the model reads; the walk moves it by hand. */
    @Volatile var monotonicMs: Long = 0L

    val m: IphoneTrustModel

    private val closed = AtomicBoolean()

    init {
        // A walk the test does not close (a failure before its `use` began) still ends with its world.
        world.onClose { close() }
        engineApi.linksFlow.answersPollMs = Long.MAX_VALUE
        m = runBlocking(main) {
            engineApi.start()
            IphoneTrustModel(api, scope, JOIN_BASE, { monotonicMs }).also { it.onSnapshot(api.snapshot) }
        }
    }

    /** [block] on the iPhone's main thread. */
    suspend fun <T> onMain(block: suspend CoroutineScope.() -> T): T = withContext(main, block)

    /** The snapshot on show, read on the main thread. */
    suspend fun snapshot(): AppSnapshot = onMain { api.snapshot }

    /** Swift draws: the model is told of the snapshot on show. */
    suspend fun draw() = onMain { m.onSnapshot(api.snapshot) }

    /** One intent through the model as a screen runs it, joined off the main thread, then drawn: its result. */
    suspend fun <R : IntentResult> intent(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        val job = onMain { m.run(intent) { result = it } }
        job.join()
        draw()
        return assertNotNull(result, "the intent ended without a result: said ${m.said.value}, went wrong ${m.wentWrong.value}")
    }

    /** An intent launched through the model and not waited for: [Launched.result] once it answered. */
    suspend fun <R : IntentResult> launch(intent: suspend AppApi.() -> R): Launched<R> {
        val answer = CompletableDeferred<R>()
        val job = onMain { m.run(intent) { answer.complete(it) } }
        return Launched(job, answer)
    }

    class Launched<R>(val job: Job, val answer: CompletableDeferred<R>) {
        /** The answer, once the intent ended; null when it ended without one (a lock's throw, said as the lock). */
        suspend fun result(): R? {
            job.join()
            return if (answer.isCompleted) answer.await() else null
        }
    }

    /** A plain act through the model, as a screen does it, then drawn. */
    suspend fun step(intent: AppApi.() -> Unit) {
        onMain { m.act(intent) }
        draw()
    }

    /** The person's lock, through the model. */
    suspend fun lock() = onMain { m.lock() }

    /** The content the model hands now (its flow); null when none. */
    suspend fun contentFlow(): VaultContent? = onMain { m.content.value }

    /** The content the app reaches now ([IphoneTrustModel.contentNow]); null when none. */
    suspend fun contentNow(): VaultContent? = onMain { m.contentNow() }

    /** The content the model hands, which a step needs. */
    suspend fun content(): VaultContent = assertNotNull(contentFlow(), "a content is handed: phase ${snapshot().phase}")

    /** The names [c] lists now, sorted. */
    suspend fun names(c: VaultContent): List<String> = onMain { c.state.items.map { it.name }.sorted() }

    /** The names the content the model hands lists now, sorted. */
    suspend fun names(): List<String> = names(content())

    /** A login saved through the content the model hands, as a screen calls it. */
    suspend fun save(name: String, password: String = "pw of $name"): ActionResult = onMain { content().saveLogin(null, login(name, password), null) }

    /** A sync through the content the model hands, as the app runs one when it returns to the foreground. */
    suspend fun sync(): ActionResult = onMain { content().syncQuietly() }

    /** Through the first screens to the server's Trust Gate, confirmed: [Steps]' typed address. */
    private suspend fun ownServer() {
        step { entry.openOwnServer(at()) }
        val own = onMain { api.at<EntryScreen.OwnServer>() }
        assertEquals(ServerResult.DONE, intent { entry.submitServerAddress(own, world.origin) }, "the address: ${world.proxy.tail()}")
        val gate = onMain { api.at<EntryScreen.TrustGate>() }
        assertEquals(ServerResult.DONE, intent { entry.confirmTrustGate(gate) })
    }

    /** Through the first screens to a new account's first kit for [email] on an open server, on show and not confirmed. */
    suspend fun signUpToKit(email: String, name: String = "Iris") {
        ownServer()
        val server = onMain { api.at<EntryScreen.Server>() }
        assertEquals(ServerResult.DONE, intent { entry.createAccountHere(server) })
        val asks = onMain { api.at<EntryScreen.SignUpEmail>() }
        assertEquals(SignUpStartResult.DONE, intent { entry.startSignUp(asks, email, true) })
        val code = Steps.awaitCode(world.server, email)
        val codeScreen = onMain { api.at<EntryScreen.SignUpCode>() }
        assertEquals(CodeResult.DONE, intent { entry.verifySignUpCode(codeScreen, code) })
        val form = onMain { api.at<EntryScreen.CreateAccount>() }
        assertEquals(CreateAccountResult.DONE, intent { entry.createAccount(form, NewAccountInput(email, name, Steps.PASSWORD, true)) }, "the account: ${world.proxy.tail()}")
        onMain { api.at<EntryScreen.Kit>() }
    }

    /** The kit on show, read through the model's hold: its groups, as the screen draws them. */
    suspend fun readKit(): List<String> = onMain {
        val reveal = api.at<EntryScreen.Kit>().kit
        assertTrue(m.kitHold.reveal(reveal), "the kit's reveal is held")
        (0 until m.kitHold.groupCount).map { assertNotNull(m.kitHold.group(it)).concatToString() }
    }

    /** On to the kit's confirm step, its fields typed with [groups] through the hold: the confirm screen. */
    suspend fun typeKit(groups: List<String>): KitScreen {
        val reveal = onMain { api.at<EntryScreen.Kit>().kit }
        step { kit.proceedToConfirm(reveal) }
        return onMain {
            val confirm = api.at<EntryScreen.Kit>().kit
            m.kitHold.startTyping(confirm)
            confirm.groupsToType.forEachIndexed { i, g -> m.kitHold.type(confirm, i, groups[g - 1].toCharArray()) }
            confirm
        }
    }

    /** The typed kit confirmed through the model ([IphoneTrustModel.confirmTypedKit]), not waited for. */
    suspend fun confirmTyped(confirm: KitScreen): CompletableDeferred<KitConfirmResult> {
        val answer = CompletableDeferred<KitConfirmResult>()
        onMain { m.confirmTypedKit(confirm) { answer.complete(it) } }
        return answer
    }

    /** The kit on show read, typed back and confirmed through the model: its groups. */
    suspend fun confirmKit(): List<String> {
        val groups = readKit()
        val confirm = typeKit(groups)
        val answer = confirmTyped(confirm)
        assertEquals(KitConfirmResult.DONE, withTimeout(60_000) { answer.await() }, "the kit is confirmed: ${world.proxy.tail()}")
        draw()
        return groups
    }

    /** A new account for [email] made on this iPhone on an open server, its kit confirmed: the vault opens. Its kit's groups. */
    suspend fun signUp(email: String, name: String = "Iris"): List<String> {
        signUpToKit(email, name)
        val groups = confirmKit()
        assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the vault opens")
        return groups
    }

    /** The password sign-in of [email] on this iPhone: the typed address through the Trust Gate, then the password. */
    suspend fun signIn(email: String, password: String = Steps.PASSWORD) {
        step { entry.openSignIn(at()) }
        step { entry.openPasswordSignIn(at()) }
        val choose = onMain { api.at<EntryScreen.SignInServer>() }
        assertEquals(ServerResult.DONE, intent { entry.chooseOwnServer(choose, world.origin) }, "the address: ${world.proxy.tail()}")
        onMain { api.snapshot.entry as? EntryScreen.TrustGate }?.let { gate -> assertEquals(ServerResult.DONE, intent { entry.confirmTrustGate(gate) }) }
        val form = onMain { api.at<EntryScreen.SignIn>() }
        assertEquals(SignInAnswer.DONE, intent { entry.submitSignIn(form, email, password) }, "signed in: ${world.proxy.tail()}")
        assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the vault opens")
    }

    /** From the lock screen of a session the server ended to the first screen, through the model, as its button does. */
    suspend fun toFirstScreenAfterTheEnd() {
        val locked = assertNotNull(snapshot().locked, "the lock screen is on show")
        assertTrue(locked.signedOutByServer, "the lock screen is that of a session the server ended")
        step { signInAgain(locked) }
        onMain { api.at<EntryScreen.FirstRun>() }
    }

    /** The lock screen's unlock with the master password, through the model. */
    suspend fun unlock(password: String = Steps.PASSWORD) {
        val locked = assertNotNull(snapshot().locked, "the lock screen is on show")
        assertEquals(VaultUnlockResult.DONE, intent { unlock(locked, password) }, "unlocked: ${world.proxy.tail()}")
        assertEquals(AppPhase.UNLOCKED, snapshot().phase)
    }

    /** The model, the engine and the main thread end; once, whether the test or the world closes the walk first. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { runBlocking(main) { m.close() } }
        runCatching { runBlocking(main) { engineApi.close() } }
        scope.cancel()
        main.close()
    }
}

/**
 * Every object reachable from [root], deeply: fields, lists, maps, arrays, the scope's jobs and the continuations of
 * the work under way. Objects in [stop] are not walked into, and neither is any object of the shared code outside the
 * iPhone's model ([stopAtTheEngine]), except a frame of its work, which is followed only to the frame that called it:
 * what the engine keeps is then not the model's. Nothing of the server, the proxy, the command-line tool, the HTTP
 * client or a thread is walked into either: they are not the device's memory under test.
 */
fun deeplyReached(root: Any, stop: List<Any>, stopAtTheEngine: Boolean): List<Any> {
    val seen = java.util.IdentityHashMap<Any, Boolean>()
    val out = ArrayList<Any>()
    val queue = ArrayDeque<Any>()
    queue.add(root)
    val frameCaller = Class.forName("kotlin.coroutines.jvm.internal.BaseContinuationImpl").getDeclaredField("completion").also { it.isAccessible = true }
    val outside = listOf("io.silencelen.andvari.server.", "io.silencelen.andvari.cli.", "io.silencelen.andvari.hostile.", "io.ktor.", "java.net.http.", "jdk.internal.net.")
    while (queue.isNotEmpty()) {
        check(seen.size < 1_500_000) { "the walk did not end: it would prove nothing" }
        val o = queue.removeFirst()
        if (seen.put(o, true) != null || stop.any { it === o }) continue
        val c = o.javaClass
        val name = c.name
        if (outside.any { name.startsWith(it) }) continue
        if (stopAtTheEngine && name.startsWith("io.silencelen.andvari.core.") && !name.startsWith("io.silencelen.andvari.core.iphone.")) {
            if (frameCaller.declaringClass.isInstance(o)) frameCaller.get(o)?.let { queue.add(it) }
            continue
        }
        out += o
        if (o is String || o is CharArray || o is ByteArray || o is Class<*> || o is ClassLoader || o is Thread || o is Number || o is Boolean || o is Char || o is Enum<*>) continue
        if (c.isArray) {
            if (!c.componentType.isPrimitive) (o as Array<*>).forEach { if (it != null) queue.add(it) }
            continue
        }
        if (o is Collection<*>) runCatching { o.forEach { if (it != null) queue.add(it) } }
        if (o is Map<*, *>) runCatching { o.forEach { (k, v) -> k?.let { queue.add(it) }; v?.let { queue.add(it) } } }
        if (name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.")) continue
        for (f in runCatching { fields(c) }.getOrDefault(emptyList())) if (!f.type.isPrimitive) runCatching { f.get(o) }.getOrNull()?.let { queue.add(it) }
    }
    return out
}

private fun fields(c: Class<*>) = generateSequence(c) { it.superclass }.takeWhile { it != Any::class.java }
    .flatMap { it.declaredFields.asSequence() }.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }.toList()

/** Every object the model reaches through its own fields, its flows' values and the kit hold's, one level into lists and arrays. */
fun reached(m: IphoneTrustModel): List<Any> {
    val out = ArrayList<Any>()
    fun add(v: Any?) {
        when (v) {
            null -> Unit
            is StateFlow<*> -> add(v.value)
            is Array<*> -> { out += v; v.forEach { if (it != null) out += it } }
            is Collection<*> -> v.forEach { if (it != null) out += it }
            else -> out += v
        }
    }
    for (f in fields(IphoneTrustModel::class.java)) add(f.get(m))
    for (f in fields(KitHold::class.java)) add(f.get(m.kitHold))
    return out
}

/**
 * Of [found], what holds one of [texts], as a `String` or as chars: the kinds of the objects. A `String` counts when it
 * is one of [texts], or, unless [exact], when it holds one (a kit's group is four characters, so over the engine's many
 * encoded strings only an exact match says anything).
 */
fun holding(found: List<Any>, texts: List<String>, exact: Boolean = false): List<String> = found.filter { o ->
    (o is String && texts.any { if (exact) it == o else it in o }) || (o is CharArray && o.concatToString().let { s -> texts.any { it in s } })
}.map { it.javaClass.simpleName }

/**
 * Launch [block] in this scope (the iPhone's main thread), as a screen launches a content's call. What it throws still
 * escapes into the scope (a crash on the phone), and the answer carries it too, so a walk need not wait for nothing.
 */
fun <T> CoroutineScope.screenCall(block: suspend () -> T): CompletableDeferred<T> {
    val d = CompletableDeferred<T>()
    launch {
        try {
            d.complete(block())
        } catch (t: Throwable) {
            d.completeExceptionally(t)
            throw t
        }
    }
    return d
}
