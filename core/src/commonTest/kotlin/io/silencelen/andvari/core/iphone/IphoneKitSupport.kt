package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** A new master password for the recoveries and registrations of the kit's cases. */
internal const val NEW_PASSWORD = "a brand new master password"

/** The fake, counting the model's locks and its dismissals of the kit's notice, as the engine would see them. */
internal class Locks(val fake: FakeAppApi) : AppApi by fake {
    var locks = 0
        private set

    val dismissed = ArrayList<KitWipedNotice>()

    /** The snapshot cannot be read while this is set: the engine's fault, contained by the model. */
    var snapshotFails = false

    override val snapshot: AppSnapshot
        get() = if (snapshotFails) throw IllegalStateException("the snapshot cannot be read") else fake.snapshot

    override fun lock() {
        locks++
        fake.lock()
    }

    override fun dismissKitWiped(notice: KitWipedNotice) {
        dismissed += notice
        fake.dismissKitWiped(notice)
    }
}

/** A clock the case moves by hand. */
internal class HandClock(var now: Long = 0L) {
    val read: () -> Long = { now }
}

/** The model over [scene] with its locks counted and its clock in the case's hand. */
internal class KitBed(scene: FakeScene, val crashes: Crashes = Crashes(), val clock: HandClock = HandClock()) {
    val fake: FakeAppApi = fake(scene)
    val api = Locks(fake)
    val m: IphoneTrustModel = model(api, crashes, clock.read)

    val kit: KitScreen? get() = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: api.snapshot.account?.kit

    fun seen() = m.onSnapshot(api.snapshot)

    /** On the account form: the person taps Create (no screen has drawn the answer yet). */
    fun createAccount() {
        val screen = assertIs<EntryScreen.CreateAccount>(api.snapshot.entry)
        m.run({ entry.createAccount(screen, NewAccountInput("", "Ada", NEW_PASSWORD, true)) })
    }

    /** On the new-password step of a recovery, with another account taken meanwhile: the kit comes with its refusal. */
    fun recoverWithRefusal() {
        fake.script.anotherAccountTakenDuringCommit = true
        m.run({ entry.chooseReplacementPassword(assertIs(snapshot.entry), NEW_PASSWORD) })
        seen()
        assertNotNull(assertIs<EntryScreen.Kit>(api.snapshot.entry).kit.notKeptLine)
    }

    /** The kit on show revealed through the hold, moved to its confirm step, and typed back right through the hold. */
    fun typeBack() {
        val reveal = assertNotNull(kit)
        check(m.kitHold.reveal(reveal)) { "the kit on show is revealed" }
        val groups = (0 until m.kitHold.groupCount).map { assertNotNull(m.kitHold.group(it)).copyOf() }
        m.act { this.kit.proceedToConfirm(reveal) }
        seen()
        val confirm = assertNotNull(kit)
        m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> m.kitHold.type(confirm, i, groups[g - 1]) }
        m.confirmTypedKit(confirm)
        seen()
    }
}
