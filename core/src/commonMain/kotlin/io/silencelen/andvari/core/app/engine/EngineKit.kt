package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.onboard.KitConfirm
import io.silencelen.andvari.core.client.onboard.RevealedKit
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.model.wire.WireErrors

/**
 * The recovery kit's capture gate (§10) over the engine's [RevealedKit] and `confirmKit`: reveal, "Type groups …",
 * and the server's record of the confirmation. One kit is on show at a time, in the entry journey ([inEntry]) or in
 * Settings. Its secret is readable only on the reveal step and is wiped once the kit is confirmed or left.
 */
internal class EngineKit(private val app: EngineAppApi) : KitApi {
    private class Showing(
        var reason: KitReason,
        val email: String,
        val instance: InstanceLabel,
        val origin: String,
        val inEntry: Boolean,
        val onDone: () -> Unit,
    ) {
        var kit: RevealedKit? = null
        var step: KitStep = KitStep.MAKING
        var groups: List<Int> = emptyList()
        var failed: Int = 0
        var screen: KitScreen? = null
        var madeAtMs: Long = 0L

        /** Shown with a refusal: no session holds the account, so the confirm is checked here only ([KitScreen.notKeptLine]). */
        var notKept: io.silencelen.andvari.core.app.CopyKey? = null

        /** This kit was made while a kit shown here before was never confirmed at the server ([KitScreen.earlierKitVoidLine]). */
        var replacesShown = false

        /** Published at least once while the app was on show ([EngineAppApi.away] false): it may have been seen. */
        var seen = false

        /** Three wrong entries voided the kit on show: the step is [KitStep.NOT_MADE] until a new kit is made. */
        var checkFailed = false

        /** This kit was made after three wrong entries voided the one before ([KitScreen.earlierKitVoidLine]). */
        var afterThreeWrong = false

        /** This check came back after a lock and an unlock ([KitScreen.resumedLine]). */
        var resumed = false

        fun wipe() {
            kit?.wipe()
            kit = null
        }
    }

    private var showing: Showing? = null

    /** The kit screen on show in the entry journey, or null. */
    val entryScreen: KitScreen? get() = showing?.takeIf { it.inEntry }?.screen

    /** The origin of the account whose kit is on show in the entry journey, or null. */
    val entryOrigin: String? get() = showing?.takeIf { it.inEntry }?.origin

    /** The kit screen on show in Settings, or null. */
    fun accountKit(): KitScreen? = showing?.takeIf { !it.inEntry }?.screen

    /**
     * A kit of a committed change is on show in the journey with the keeper's refusal ([showNotKept]): the account's only
     * kit. The end, the sign-out or the removal of another account kept here leaves it on show; a lock wipes it, and the
     * screen after says so ([io.silencelen.andvari.core.app.AppSnapshot.kitWiped]).
     */
    val notKeptOnShow: Boolean get() = showing?.let { it.inEntry && it.notKept != null && it.kit != null } == true

    /** For the kit of [notKeptOnShow]: (whether it came after a recovery, its account's address); null when none is on show. */
    fun notKeptRoad(): Pair<Boolean, String>? = showing?.takeIf { it.inEntry && it.notKept != null && it.kit != null }?.let {
        (it.reason != KitReason.FIRST_KIT) to it.email
    }

    /** With [notKeptRoad]: the server of the kit's account. */
    fun notKeptOrigin(): String? = showing?.takeIf { it.inEntry && it.notKept != null && it.kit != null }?.origin

    /** The kit on show was published while the app was on show (or no kit is on show). */
    val shownSeen: Boolean get() = showing?.seen != false

    /** The app is on show again: a kit on show now is seen. */
    fun seenNow() {
        showing?.seen = true
    }

    /** Show [kit], made by a registration or a recovery commit, on its reveal step. [onDone] runs once it is confirmed. */
    fun show(kit: RevealedKit, reason: KitReason, email: String, instance: InstanceLabel, origin: String, inEntry: Boolean, onDone: () -> Unit) {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry, onDone)
        s.kit = kit
        s.step = KitStep.REVEAL
        s.madeAtMs = app.engine.clock()
        showing = s
        markShown(s)
        remake(s)
    }

    /**
     * Show [kit], which a commit made at the server although this device then refused the session (the engine handed it
     * up with the refusal), on its reveal step with [line]. The server holds a piece of it and the old kit is dead, so it
     * is never dropped unshown: it is wiped only once the person typed its groups ([confirmKit], checked here, as no
     * session can tell the server), or left. [onDone] runs after that confirmation.
     */
    fun showNotKept(kit: RevealedKit, reason: KitReason, line: io.silencelen.andvari.core.app.CopyKey, email: String, instance: InstanceLabel, origin: String, onDone: () -> Unit) {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry = true, onDone)
        s.kit = kit
        s.notKept = line
        s.step = KitStep.REVEAL
        s.madeAtMs = app.engine.clock()
        showing = s
        markShown(s)
        remake(s)
    }

    /**
     * A sign-in found the kit never saved (§10): make a fresh one now with [password] (taken: wiped here), then show
     * it. When that fails the screen is on [KitStep.NOT_MADE] and [retryKit] asks for the password again. The vault
     * stays shut until a kit is confirmed.
     */
    suspend fun make(password: CharArray, reason: KitReason, email: String, instance: InstanceLabel, origin: String, inEntry: Boolean, onDone: () -> Unit): KitConfirmResult {
        drop()
        val s = Showing(reason, email, instance, origin, inEntry, onDone)
        showing = s
        remake(s)
        return rotate(s, password)
    }

    /** Leave the kit: its secret and any held password are wiped, and so is a check held across a lock ([dropAtLock]). */
    fun drop() {
        showing?.wipe()
        showing = null
        dropHeld()
    }

    /**
     * The check of a kit made in Settings, held across a lock: everything but the kit's secret is what the check shows
     * anyway (the account, the server, which groups are asked, the wrong entries so far); the secret is [sealed] under the
     * account's own vault key (the UVK, [Ad.heldKit]), which the lock wipes and only an unlock with the master password
     * brings back. Memory only: a restart forgets it, and the next unlock makes a fresh kit as before.
     */
    private class Held(
        val origin: String,
        val userId: String,
        val email: String,
        val instance: InstanceLabel,
        val pieceId: String,
        val accountId: String,
        val groups: List<Int>,
        val failed: Int,
        val madeAtMs: Long,
        val sealed: ByteArray,
    )

    private var held: Held? = null

    /** The sealed secret of the check held across a lock, or null. */
    internal val heldSealed: ByteArray? get() = held?.sealed

    /** A kit's secret is in memory in the clear (a kit is on show). */
    internal val holdsKitInTheClear: Boolean get() = showing?.kit != null

    /** The check held across a lock goes. */
    fun dropHeld() {
        held?.sealed?.fill(0)
        held = null
    }

    /**
     * A lock: the kit on show goes, as [drop]. A kit made in Settings that reached its check is first held, its secret
     * sealed under the account's key while that key is still here ([Held]); a kit still on its reveal, or any other kit,
     * is wiped as before. With no kit on show, a check held before stays held.
     */
    fun dropAtLock() {
        val s = showing
        if (s != null) {
            dropHeld()
            if (s.reason == KitReason.MADE_IN_SETTINGS && s.step == KitStep.CONFIRM && s.notKept == null) held = seal(s)
            s.wipe()
            showing = null
        }
    }

    private fun seal(s: Showing): Held? {
        val kit = s.kit ?: return null
        val est = app.keeper.established?.takeIf { it.origin == s.origin } ?: return null
        val sealed = try {
            est.account.uvk.use { k -> io.silencelen.andvari.core.crypto.Envelope.seal(app.crypto, k, kit.secret, Ad.heldKit(est.userId, kit.pieceId)) }
        } catch (e: Exception) {
            // The keys are gone already, or the seal failed: the kit is wiped, as a lock did before.
            return null
        }
        return Held(s.origin, est.userId, s.email, s.instance, kit.pieceId, kit.accountId, s.groups, s.failed, s.madeAtMs, sealed)
    }

    /**
     * At an unlock that asks for a kit before the vault: the check held across the lock comes back on show in the journey,
     * on its check step for the same kit, when it is this account's at this server, it is not older than [HELD_CHECK_MS]
     * and it opens under the account's key. [onDone] runs once it is confirmed. False (and the held check is gone) when it
     * does not come back: the caller makes a fresh kit as before.
     */
    fun resumeHeld(onDone: () -> Unit): Boolean {
        val h = held ?: return false
        held = null
        val now = app.engine.clock()
        val est = app.keeper.established
        if (est == null || est.origin != h.origin || est.userId != h.userId || now < h.madeAtMs || now - h.madeAtMs > HELD_CHECK_MS) {
            h.sealed.fill(0)
            return false
        }
        val pin = app.trust.pinFor(h.origin)
        val secret = try {
            est.account.uvk.use { k -> io.silencelen.andvari.core.crypto.Envelope.open(app.crypto, k, h.sealed, Ad.heldKit(h.userId, h.pieceId)) }
        } catch (e: Exception) {
            null
        } finally {
            h.sealed.fill(0)
        } ?: return false
        val qr = pin?.let { io.silencelen.andvari.core.trust.RecoveryKit.composeQr(h.origin, it.card0Hash, est.emailNorm, secret) }
        if (qr == null) {
            secret.fill(0)
            return false
        }
        val kit = RevealedKit(io.silencelen.andvari.core.trust.RecoveryKit.groups(secret), qr, h.pieceId, h.accountId, secret)
        kit.challenge = h.groups
        kit.failures = h.failed
        showing?.wipe()
        val s = Showing(KitReason.MADE_IN_SETTINGS, h.email, h.instance, h.origin, inEntry = true, onDone)
        s.kit = kit
        s.step = KitStep.CONFIRM
        s.groups = h.groups
        s.failed = h.failed
        s.madeAtMs = h.madeAtMs
        s.resumed = true
        showing = s
        remake(s)
        return true
    }

    /** Three wrong entries: the kit is void and wiped; the screen asks for the master password to make a new one. */
    private fun voidAfterThreeWrong(s: Showing) {
        s.wipe()
        s.failed = 0
        s.groups = emptyList()
        s.resumed = false
        s.checkFailed = true
        s.step = KitStep.NOT_MADE
        remake(s)
    }

    private fun remake(s: Showing) {
        // Every kit carries its idle limit: the policy this device keeps for the kit's server (the account's own, in
        // Settings), five minutes where it keeps none; at most five minutes for a kit shown with a refusal.
        val policy = runCatching { app.policies.get(s.origin)?.autoLockSeconds }.getOrNull()
        val (limit, warnBefore, warning) = KitScreen.idleLimits(policy, s.notKept != null)
        val void = when {
            s.step != KitStep.REVEAL -> null
            s.afterThreeWrong -> io.silencelen.andvari.core.app.CopyKey.KIT_NEW_AFTER_THREE_WRONG
            s.replacesShown -> io.silencelen.andvari.core.app.CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID
            else -> null
        }
        val resumed = if (s.resumed && s.step == KitStep.CONFIRM) io.silencelen.andvari.core.app.CopyKey.KIT_CHECK_RESUMED else null
        s.screen = KitScreen(s.reason, s.step, s.email, s.instance, if (s.step == KitStep.CONFIRM) s.groups else emptyList(), s.failed, s.notKept,
            limit, warnBefore, warning, void, resumed, s.checkFailed && s.step == KitStep.NOT_MADE)
        if (!app.away) s.seen = true
        app.publish()
    }

    /**
     * The mark at rest that a kit for [Showing.email] at [Showing.origin] is on show and not confirmed at the server: only
     * the address and the origin, never anything of the kit. It stays until a kit is confirmed there ([confirmKit]), so a
     * kit made later for the account, in this run or after a restart, says that the earlier one no longer works. A kit
     * typed back with a refusal ([confirmNotKept]) keeps it: the server holds that kit unconfirmed, and the next sign-in
     * replaces it.
     */
    private fun markShown(s: Showing) {
        runCatching { app.engine.state.set(shownKey(s), "1") }
    }

    /** A kit for this account was shown here and never confirmed at the server ([markShown]). */
    private fun shownBefore(s: Showing): Boolean = runCatching { app.engine.state.get(shownKey(s)) != null }.getOrDefault(false)

    private fun shownKey(s: Showing): String = shownKey(s.origin, s.email)

    internal companion object {
        /**
         * [markShown]'s record: `ovh.kit.shown|<origin>|<address>`. A record of that server like the others: registered at
         * the start ([io.silencelen.andvari.core.client.pin.PinStore.carryWithMoves]), so a followed move carries it and
         * "Forget this server" deletes it; the account's deletion on this device and the forgetting of an earlier account
         * under the address delete it by name ([shownKey]).
         */
        const val SHOWN_KEY = "ovh.kit.shown|"

        /**
         * How long after its making a kit's check held across a lock can come back: one day. Long enough to fetch the
         * saved kit from another device, a printer or a drawer and come back; short enough that a check given up on does
         * not sit sealed in memory for good. Past it the next unlock makes a fresh kit, which voids this one at the server.
         */
        const val HELD_CHECK_MS = 24 * 60 * 60_000L

        /** The mark's key for [email] at [origin]: the address as the keeper normalises it (lowercased where it is not one). */
        fun shownKey(origin: String, email: String): String =
            SHOWN_KEY + origin + "|" + (io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(email) ?: email.trim().lowercase())
    }

    private fun on(screen: KitScreen): Showing? = showing?.takeIf { it.screen === screen }

    /** `PUT /recovery/self-setup`† with [password] (taken: the engine wipes it), and the fresh kit on its reveal. */
    private suspend fun rotate(s: Showing, password: CharArray): KitConfirmResult {
        val settings = settings(s.origin)
        if (settings == null) {
            password.fill('\u0000')
            return KitConfirmResult.STALE
        }
        val userId = app.keeper.established?.userId
        val r = try {
            app.working { settings.rotateKit(password) }
        } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
            // A lock before the request went: nothing was sent, the old kit stands.
            return KitConfirmResult.STALE
        }
        // The server replaced the kit: the old one is void and the new one is not confirmed until it is, whatever the
        // screen does next (a lock, a crash, the screen left).
        if (r is Reauthed.Done && userId != null) app.keeper.recoveryUnconfirmed(userId)
        // An answer that does not say whether the server took the kit (none came, a 5xx, a piece id that does not read,
        // a kit that cannot be composed here): the old kit may be void already. The server's own flag is read once, by
        // the read an opening makes, before the answer: it lowers the mark only when the server says the kit is not
        // confirmed, and changes nothing when that read gets no answer, so a kit that never reached the server never
        // keeps the vault shut offline. Awaited inside [EngineAppApi.working], as the password change's own read is: the
        // answer waits for it. A lock during it leaves the mark as the server said, and the kit's screen is gone after.
        if (userId != null && unsettled(r) && app.keeper.session?.endedByServer != true) {
            app.working { app.readAccountKeys(s.origin, userId) }
        }
        if (showing !== s) {
            if (r is Reauthed.Done) r.value.wipe()
            return KitConfirmResult.STALE
        }
        return when (r) {
            is Reauthed.Done -> {
                s.kit = r.value
                s.step = KitStep.REVEAL
                s.failed = 0
                s.madeAtMs = app.engine.clock()
                // The server replaced the account's kit: one shown here before and never confirmed is void now.
                s.replacesShown = shownBefore(s)
                // After three wrong entries the reveal says that this new kit voided the one before.
                s.afterThreeWrong = s.checkFailed
                s.checkFailed = false
                s.resumed = false
                markShown(s)
                remake(s)
                KitConfirmResult.DONE
            }
            else -> {
                s.step = KitStep.NOT_MADE
                remake(s)
                reauthedTrouble(r)
            }
        }
    }

    /**
     * A rotation's answer that leaves open whether the server took the kit: [Reauthed.Unknown], and the refusal made here
     * when the kit cannot be composed, which comes after the request went whatever the server answered.
     */
    private fun unsettled(r: Reauthed<*>): Boolean =
        r == Reauthed.Unknown || (r is Reauthed.Refused && r.code == io.silencelen.andvari.core.client.recovery.WireKitRecovery.BAD_KIT)

    private fun reauthedTrouble(r: Reauthed<*>): KitConfirmResult = when (r) {
        is Reauthed.Refused -> {
            app.noteRetryAfter(r.retryAfterSeconds)
            when (r.code) {
                WireErrors.RATE_LIMITED -> KitConfirmResult.RATE_LIMITED
                WireErrors.UPGRADE_REQUIRED -> KitConfirmResult.UPDATE_REQUIRED
                Reauthed.PROOF_REFUSED -> app.proofRefused(KitConfirmResult.KEYS_NOT_KNOWN_HERE, KitConfirmResult.PROOF_REFUSED)
                else -> KitConfirmResult.FAILED
            }
        }
        Reauthed.Unknown -> KitConfirmResult.UNREACHABLE
        Reauthed.WrongPassword -> KitConfirmResult.WRONG_PASSWORD
        else -> KitConfirmResult.FAILED
    }

    /** The engine's kit rotation for the kept session at [origin]. */
    private fun settings(origin: String): WireAccountSettings? {
        val open = app.keeper.established?.takeIf { it.origin == origin } ?: return null
        val pin = app.trust.pinFor(origin) ?: return null
        val reauth = app.keeper.reauth() ?: return null
        return WireAccountSettings(origin, open.emailNorm, pin.card0Hash, open.account, app.clientFor(origin), app.crypto, reauth,
            app.keeper.accountKdfParams() ?: io.silencelen.andvari.core.crypto.KdfParams.DEFAULT, thisDevice = open.deviceId)
    }

    override fun kitDocument(screen: KitScreen): KitDocument? {
        val s = on(screen) ?: return null
        if (s.step != KitStep.REVEAL) return null
        val kit = s.kit ?: return null
        return KitDocument(s.email, s.instance, s.madeAtMs, kit.groups, kit.qr, kit.accountId)
    }

    override fun proceedToConfirm(screen: KitScreen) {
        val s = on(screen) ?: return
        val kit = s.kit ?: return
        if (s.step != KitStep.REVEAL) return
        s.groups = app.onboardingFor(s.origin).kitChallenge(kit).sorted()
        s.step = KitStep.CONFIRM
        remake(s)
    }

    /**
     * Refused: once a kit is at its check, nothing in andvari shows it again (decided on 7 December 2026). At the check
     * the step stays where it is and nothing of the kit reaches a screen; on every other step it does nothing, as before.
     */
    override fun showKitAgain(screen: KitScreen) {
        on(screen) ?: return
    }

    /** A confirmed kit opens the vault it was made for (its [Showing.onDone]). */
    override suspend fun confirmKit(screen: KitScreen, typedGroups: List<String>): KitConfirmResult = confirmKitNow(screen, typedGroups)

    private suspend fun confirmKitNow(screen: KitScreen, typedGroups: List<String>): KitConfirmResult {
        val s = on(screen) ?: return KitConfirmResult.STALE
        val kit = s.kit ?: return KitConfirmResult.STALE
        if (s.step != KitStep.CONFIRM || typedGroups.size != s.groups.size) return KitConfirmResult.STALE
        if (s.notKept != null) return confirmNotKept(s, kit, typedGroups)
        val typed = s.groups.zip(typedGroups).toMap()
        val r = app.working { app.onboardingFor(s.origin).confirmKit(kit, typed) }
        if (showing !== s) return KitConfirmResult.STALE
        return when (r) {
            KitConfirm.Confirmed -> {
                app.keeper.recoveryConfirmed()
                runCatching { app.engine.state.set(shownKey(s), null) }
                // A kit made now names the server's address as it is: one asked for after a move is no longer due.
                app.newKitDone(s.origin)
                s.wipe()
                showing = null
                s.onDone()
                app.publish()
                KitConfirmResult.DONE
            }
            KitConfirm.Wrong -> {
                s.failed++
                remake(s)
                KitConfirmResult.MISMATCH
            }
            // The kit is void (its secret is wiped already) and never on show again; a new one is made with the password.
            KitConfirm.NewKitNeeded -> {
                voidAfterThreeWrong(s)
                KitConfirmResult.MISMATCH
            }
            is KitConfirm.Unrecorded -> when (r.code) {
                WireErrors.RATE_LIMITED -> KitConfirmResult.RATE_LIMITED
                WireErrors.UPGRADE_REQUIRED -> KitConfirmResult.UPDATE_REQUIRED
                // A newer kit made elsewhere: this one is void, and a fresh one needs the password (retryKit).
                "recovery_piece_stale" -> {
                    s.wipe()
                    s.reason = KitReason.REPLACED_ELSEWHERE
                    s.step = KitStep.NOT_MADE
                    s.failed = 0
                    s.groups = emptyList()
                    remake(s)
                    KitConfirmResult.REPLACED
                }
                "unreachable" -> KitConfirmResult.UNREACHABLE
                else -> KitConfirmResult.FAILED
            }
        }
    }

    /**
     * The confirm of a kit shown with a refusal ([showNotKept]): the groups are checked on this device against the kit's
     * own secret, as the engine checks them before it tells the server; no session exists to record it there (the next
     * sign-in reads the server's own record and asks for a kit again where it holds none confirmed). Three wrong entries
     * void the kit: it is wiped as a lock wipes it, the screen after says so once ([EngineAppApi.kitVoidedNotKept]), and
     * the next sign-in makes a new one, which replaces its piece at the server. Only a match or that wipe ends it.
     */
    private fun confirmNotKept(s: Showing, kit: RevealedKit, typedGroups: List<String>): KitConfirmResult {
        if (!io.silencelen.andvari.core.trust.RecoveryKit.confirmMatches(kit.secret, s.groups, typedGroups)) {
            s.failed++
            if (s.failed >= 3) {
                app.kitVoidedNotKept()
                return KitConfirmResult.MISMATCH
            }
            remake(s)
            return KitConfirmResult.MISMATCH
        }
        s.wipe()
        showing = null
        s.onDone()
        app.publish()
        return KitConfirmResult.DONE
    }

    override suspend fun retryKit(screen: KitScreen, password: String): KitConfirmResult {
        val s = on(screen) ?: return KitConfirmResult.STALE
        if (s.step != KitStep.NOT_MADE) return KitConfirmResult.STALE
        s.step = KitStep.MAKING
        remake(s)
        return rotate(s, password.toCharArray())
    }
}
