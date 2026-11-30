package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.boundedProbe
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Every road that closes a vault completes whatever the close throws: a held move, the close before a policy's wipe, a
 * followed move, and a lock whose own later step throws too. A vault whose close threw before it counted as closed stays
 * held, so a later end closes it.
 */
class EngineNoDirectCloseTest {
    private val crypto = createCryptoProvider()

    private class ClosingFiles(private val inner: RestoredStopRig.Files) : VaultCacheFiles by inner {
        @Volatile
        var closeThrows = false

        override fun open(fileName: String, userId: String): VaultCache {
            val cache = inner.open(fileName, userId)
            return object : VaultCache by cache {
                override fun close() {
                    if (closeThrows) throw IllegalStateException(CACHE_FAULT)
                    cache.close()
                }
            }
        }
    }

    private fun env(): Pair<RestoredStopRig.Env, ClosingFiles> {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val closing = ClosingFiles(files)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = closing, keepsAtRest = { consent.on },
            contentStores = ContentStores(crypto, records, queue))
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app) to closing
    }

    @Test fun aHeldMoveWhoseCloseThrowsLocksTheKeeperHoldsNoVaultAndThrowsOnce() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        files.closeThrows = true
        val thrown = try {
            assertFailsWith<IllegalStateException> { e.app.moveHeld(open.origin) }
        } finally {
            files.closeThrows = false
        }
        assertEquals(CACHE_FAULT, thrown.message)
        assertTrue(thrown.suppressedExceptions.isEmpty(), "the close's throw is thrown once")
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.app.keeper.established, "the keeper holds no open session")
        assertTrue(open.account.isWiped, "the account keys are wiped from memory")
        assertEquals(AppPhase.LOCKED, e.app.phase, "the phase is locked")
    }

    @Test fun aPolicyWipeWhoseCloseThrowsStillDeletesTheForbiddenCopy() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val name = with(RestoredStopRig) { e.cacheName() }
        val (o, u) = with(RestoredStopRig) { e.account() }
        e.app.lock()
        e.server.down = false
        e.server.offlineCache = false
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read")
        e.app.policyWipe.running?.join()
        assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the wipe is owed")
        files.closeThrows = true
        try {
            with(RestoredStopRig) { e.unlock() }
            e.app.policyWipe.running?.join()
        } finally {
            files.closeThrows = false
        }
        assertNull(e.files.caches[name], "the forbidden copy is deleted in the same run")
        assertTrue(name in e.files.deleted, "the copy's file was deleted")
        assertFalse(e.app.vault?.closed == true, "no closed vault is held")
    }

    @Test fun aFollowedMoveWhoseCloseThrowsStillComposesTheVaultAgain() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        files.closeThrows = true
        val thrown = try {
            assertFailsWith<IllegalStateException> { e.app.vaultMoved(open.origin) }
        } finally {
            files.closeThrows = false
        }
        assertEquals(CACHE_FAULT, thrown.message)
        assertTrue(v.closed, "the old vault is closed")
        val now = assertNotNull(e.app.vault, "a vault is composed again")
        assertTrue(now !== v, "the vault held is a new one")
        assertFalse(now.closed, "the new vault is open")
        assertEquals(AppPhase.UNLOCKED, e.app.phase)
    }

    /**
     * The forgetting after a deletion whose outcome is not known, over an open copy: the account's signed changes to shared
     * vaults that were not sent go, and the session's end is asked of the server. With [closeThrows], the vault's close
     * throws; the forgetting answers that throw at its end, and its later steps are the same.
     */
    private suspend fun forgetAfterUnknownDeletion(closeThrows: Boolean) {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val (_, u) = with(RestoredStopRig) { e.account() }
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.OUTCOME_UNKNOWN,
            e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), RestoredStopRig.EMAIL, RestoredStopRig.STRONG, null))
        val v = assertNotNull(e.app.vault, "the copy is open")
        val record = StoredVaultLogs.recordKey(u, UNSENT_VAULT, "pending")
        e.state.set(record, "signed")
        e.state.set("ovh.log|$u|pending-index", UNSENT_VAULT)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck())
        e.server.seen.clear()
        files.closeThrows = closeThrows
        try {
            if (closeThrows) {
                val thrown = assertFailsWith<IllegalStateException> { e.app.forgetAfterUnknownDeletion(check) }
                assertEquals(CACHE_FAULT, thrown.message, "the close's throw is thrown on")
            } else {
                assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(check))
            }
        } finally {
            files.closeThrows = false
        }
        assertTrue(v.closed, "the vault is closed")
        assertNull(e.app.vault, "the engine holds no vault")
        assertNull(e.state.get(record), "the signed change not sent is dropped")
        assertNull(e.state.get("ovh.log|$u|pending-index"), "with its index")
        assertTrue(WireRoute.END_SESSION in e.server.seen, "the session's end is asked of the server")
        assertEquals(AppPhase.ENTRY, e.app.phase)
    }

    @Test fun theForgettingAfterAnUnknownDeletionWhoseCloseThrowsStillDropsTheUnsentAndEndsTheSession() = boundedProbe {
        forgetAfterUnknownDeletion(closeThrows = false)
        forgetAfterUnknownDeletion(closeThrows = true)
    }

    @Test fun aLockWhoseCloseAndLaterStepBothThrowThrowsTheClosesWithTheOtherSuppressed() = boundedProbe {
        val (e, files) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        // The later step that throws is the lock's own publish of the locked phase, after the close.
        val listenerFault = IllegalStateException(LISTENER_FAULT)
        e.app.observe { if (it.phase == AppPhase.LOCKED) throw listenerFault }
        files.closeThrows = true
        val thrown = try {
            assertFailsWith<IllegalStateException> { e.app.lock() }
        } finally {
            files.closeThrows = false
        }
        assertEquals(CACHE_FAULT, thrown.message, "the close's throw is the one thrown")
        assertEquals(listOf<Throwable>(listenerFault), thrown.suppressedExceptions, "the later step's throw is added to it")
        assertTrue(v.closed)
        assertNull(e.app.vault)
        assertNull(e.app.keeper.established, "the keeper is locked")
        assertTrue(open.account.isWiped)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the lock was published")
    }

    @Test fun aCloseThatThrowsBeforeTheVaultCountsAsClosedLeavesItHeldForASecondEnd() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        v.beforeClosing = { throw IllegalStateException(UNCLOSED_FAULT) }
        val thrown = assertFailsWith<IllegalStateException> { e.app.lock() }
        assertEquals(UNCLOSED_FAULT, thrown.message)
        assertFalse(v.closed, "the vault does not count as closed")
        assertSame(v, e.app.vault, "the engine still holds that vault")
        assertEquals(AppPhase.LOCKED, e.app.phase)
        assertNull(e.app.content, "nothing of it is shown")
        v.beforeClosing = null
        e.app.close()
        assertTrue(v.closed, "the second end closes it")
        assertNull(e.app.vault, "and the engine lets it go")
    }

    @Test fun aHeldMoveAndAFollowedMoveThatThrowNothingBehaveAsBefore() = boundedProbe {
        val (e, _) = env()
        with(RestoredStopRig) { e.copyAtRest() }
        val v = assertNotNull(e.app.vault)
        val open = assertNotNull(e.app.keeper.established)
        e.app.vaultMoved(open.origin)
        assertTrue(v.closed)
        val now = assertNotNull(e.app.vault)
        assertFalse(now.closed)
        e.app.moveHeld(open.origin)
        assertTrue(now.closed)
        assertNull(e.app.vault)
        assertNull(e.app.keeper.established)
        assertEquals(AppPhase.LOCKED, e.app.phase)
    }

    private companion object {
        const val UNSENT_VAULT = "00000000-0000-4000-8000-0000000000f1"
        const val CACHE_FAULT = "the cache file cannot be closed now"
        const val LISTENER_FAULT = "a screen cannot take the snapshot now"
        const val UNCLOSED_FAULT = "the running work cannot be taken now"
    }
}
