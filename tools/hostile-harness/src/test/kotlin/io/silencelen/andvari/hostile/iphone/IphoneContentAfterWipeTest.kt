package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.iphone.GuardedContent
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.hold
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The server ends the iPhone's session while a save waits for its answer (the copy at rest): on the iPhone's main thread
 * the sync that meets the end goes on before the end, posted behind it, closes the content. From the moment the
 * account's keys are wiped the content hands out nothing at all (no listener call, no new state), and the engine's
 * diagnostics name each state it did not build by the call alone, with nothing of the account. The model's guard over
 * that content retires it and hands its watchers its empty state, which carries nothing of the account in any field.
 */
class IphoneContentAfterWipeTest {
    @Test fun theContentHandsOutNothingOnceTheAccountsKeysAreWiped() = world {
        IphoneWalk(this, "iphone").use { p ->
            val op = operator()
            member("bob")
            p.signIn("bob@example.org")
            p.lock()
            p.unlock()
            assertTrue(p.copyAtRest.copies().isNotEmpty(), "the bed: the copy is at rest")
            val lines = Collections.synchronizedList(ArrayList<String>())
            p.engineApi.diagnostics = CoreLog { event, detail -> lines += "$event|$detail" }
            val account = p.onMain { assertNotNull(p.engineApi.keeper.established, "the bed: a session is open").account }
            val before = p.content()
            val afterWipe = Collections.synchronizedList(ArrayList<String>())
            // The engine's own content, under the model's guard: the guard's retiring hands its watchers the empty state
            // that says "nothing more", which is the model's word, built from nothing of the account.
            val engines = (before as? GuardedContent)?.inner ?: before
            val watch = p.onMain { engines.observe { s -> if (account.isWiped) afterWipe += "a state of ${s.items.size} item(s)" } }
            // What the model's guard itself hands its watchers once the keys are wiped (its retiring's empty state).
            val guardAfterWipe = Collections.synchronizedList(ArrayList<ContentState>())
            val guardWatch = p.onMain { before.observe { s -> if (account.isWiped) guardAfterWipe += s } }
            try {
                val gate = Gate()
                proxy.on(WireRoute.PUSH, "iphone", times = 1, handler = hold(gate))
                val save = p.scope.screenCall { before.saveLogin(null, login("Bank"), null) }
                withContext(Dispatchers.IO) { gate.awaitArrival() }
                val device = p.onMain { assertNotNull(p.engineApi.keeper.session, "a session is kept").deviceId }
                assertIs<Reauthed.Done<*>>(op.operator(op.session(origin)!!).revokeDevice(device, Steps.PASSWORD.toCharArray()), "the operator revokes the iPhone")
                gate.release()
                val answer = runCatching { withTimeout(30_000) { save.await() } }
                p.draw()
                assertTrue(account.isWiped, "the bed: the server's end wiped the account's keys")
                assertTrue(p.snapshot().phase != AppPhase.UNLOCKED, "the bed: the session ended")
                assertEquals(emptyList(), synchronized(afterWipe) { afterWipe.toList() }, "nothing is published after the keys are wiped")
                val dropped = synchronized(lines) { lines.filter { it.startsWith("content.") } }
                assertTrue(dropped.all { it == "content.keys-wiped|publish" }, "each line names the call alone: $dropped")
                assertTrue(
                    dropped.count { it == "content.keys-wiped|publish" } >= 1,
                    "the content said content.keys-wiped at least once after the wipe: $dropped",
                )
                val handed = synchronized(guardAfterWipe) { guardAfterWipe.toList() }
                assertTrue(handed.isNotEmpty(), "the bed: the model's guard handed its watchers a state after the wipe")
                val onShow = p.onMain { before.state }
                for ((i, s) in (handed + onShow).withIndex()) {
                    assertEquals(emptyList(), accountDataIn(s), "state $i after the wipe carries nothing of the account")
                }
                println("the save answered $answer; the content built nothing ${dropped.size} time(s) after the wipe")
                p.crashes.none()
            } finally {
                p.onMain {
                    guardWatch.close()
                    watch.close()
                }
            }
        }
    }

    @Test fun theSweepFindsAnAccountsDataInEveryKindOfField() {
        // The sweep itself, on a state that carries the account: a title, an id, a count and an address are each found.
        val leaking = ContentState(
            revision = 7L, items = emptyList(), query = "bob@example.org", vaults = emptyList(), vaultNotices = emptyList(),
            sync = VaultSyncState.NOT_YET, queued = 3, serverStopped = false, syncing = false, busy = false, error = null,
            notice = "Bank", trash = null, history = null, attachmentDraft = null, upload = null, held = emptyList(),
            copying = null, csvImport = null, exporting = null, health = null, pendingSaves = emptyList(),
            appliedSaves = emptyList(), deletedVaults = null, space = null, storage = null, noticeKind = null,
            lockCut = emptyList(), noticeToken = 41L,
        )
        assertEquals(
            listOf("notice", "noticeToken", "query", "queued", "revision"),
            accountDataIn(leaking).map { it.substringBefore('=') }.sorted(),
        )
    }

    private companion object {
        /**
         * Every field of [ContentState] that could carry something of an account: the titles and words (the items, the
         * vaults and their names, the notices, the error, the query, the removal line, the held vaults, the lines a lock
         * cut, the open trash, history, files, import, export, health, captures and deleted vaults), the ids (of items,
         * vaults and the notice's token) and the counts (the revision, the queue, the upload, the copy, the storage). The
         * type has no field for an account's address or kit of its own; any text where one could land is in the list.
         */
        val ACCOUNT_FIELDS = listOf(
            "revision", "items", "query", "vaults", "vaultNotices", "queued", "error", "notice", "trash", "history",
            "attachmentDraft", "upload", "held", "copying", "csvImport", "exporting", "health", "pendingSaves",
            "appliedSaves", "deletedVaults", "space", "storage", "noticeKind", "lockCut", "noticeToken", "removingLine",
        )

        /**
         * The fields of [s] that carry anything, as "name=value": every declared field of the type is read, so a field
         * added later is swept too. Empty means null, false, zero, an empty text or list, or the sync not yet run.
         */
        fun accountDataIn(s: ContentState): List<String> {
            val fields = ContentState::class.java.declaredFields.filter {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.isSynthetic
            }
            val names = fields.map { it.name }
            assertTrue(names.containsAll(ACCOUNT_FIELDS), "the sweep reads every listed field: ${ACCOUNT_FIELDS - names.toSet()}")
            return fields.mapNotNull { f ->
                f.isAccessible = true
                val v = f.get(s)
                val empty = when (v) {
                    null -> true
                    is Boolean -> !v
                    is Number -> v.toLong() == 0L
                    is CharSequence -> v.isEmpty()
                    is Collection<*> -> v.isEmpty()
                    is VaultSyncState -> v == VaultSyncState.NOT_YET
                    else -> false
                }
                if (empty) null else "${f.name}=$v"
            }
        }
    }
}
