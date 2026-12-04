package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the kit screens draw from, owned by the model ([IphoneTrustModel.kitHold]): the kit's eleven groups and its QR
 * payload while it is revealed, and the groups typed back on its confirm step. The screens keep only this holder, never
 * the kit, so every road out of the kit (its idle limit, a lock, a sign-out, the background, the cover, a fault that
 * leaves the model unable to see what is on show, and the model's end) empties it whether or not anything is drawn.
 *
 * Everything of the kit is held as chars or bytes, never as a `String`: a wipe writes zeros over each array in place
 * before it lets go of it, so no copy the model made outlives the kit. The engine's [KitDocument] is read once and not
 * kept. What the engine itself made of the kit, and what the Swift side makes of what it draws, are theirs: a
 * [KitDocument]'s own strings cannot be wiped from here, and a text the screen builds to draw a group cannot either.
 *
 * Swift draws a group from [group] each time it draws (the array itself, not a copy), the QR from the reveal's
 * picture row (which reads [qrPayloadFor]), and
 * reads [changes] to know when to draw again; the typed fields go in through [type], one array per change.
 */
class KitHold internal constructor(
    /** The engine's document of [KitScreen], or null when the engine gives none (not on show, not on its reveal). */
    private val read: (KitScreen) -> KitDocument?,
    /** Whether [KitScreen] may be read now: the kit on show, uncovered, the app on show, the model not ended. */
    private val mayRead: (KitScreen) -> Boolean,
) {
    private val changesFlow = MutableStateFlow(0)

    /** Counts the changes of what is held, so that the screens draw again; it carries nothing of the kit. */
    val changes: StateFlow<Int> get() = changesFlow

    /** The kit whose reveal is held, by identity; null when none. */
    private var revealedFor: KitScreen? = null

    private var groups: Array<CharArray> = emptyArray()

    private var qr: ByteArray? = null

    private var madeAt: Long? = null

    private var idLine: CopyLine? = null

    /** The kit whose confirm step is being typed, by identity; null when none. */
    private var typingFor: KitScreen? = null

    private var typedNow: Array<CharArray?> = emptyArray()

    private fun changed() {
        changesFlow.value = changesFlow.value + 1
    }

    /**
     * Hold the reveal of [kit], read once from the engine while [kit] is the one on show and may be drawn; true when it
     * is held now. A kit that is not on show, that is covered, or a kit the model already let go of (its screen object
     * kept from before a lock) reads nothing: a wiped kit never comes back that way.
     */
    fun reveal(kit: KitScreen): Boolean {
        if (!mayRead(kit)) {
            if (revealedFor === kit) wipe()
            return false
        }
        if (revealedFor === kit) return true
        val doc = read(kit)
        wipe()
        if (doc == null) return false
        revealedFor = kit
        groups = Array(doc.groups.size) { doc.groups[it].toCharArray() }
        qr = doc.qrPayload.encodeToByteArray()
        madeAt = doc.madeAtMs
        idLine = doc.accountIdLine
        changed()
        return true
    }

    /** How many groups are held (eleven while a reveal is held), zero otherwise. */
    val groupCount: Int get() = groups.size

    /** Group [i] (from 0) of the reveal held, as the array the hold wipes; null outside the held groups. */
    fun group(i: Int): CharArray? = groups.getOrNull(i)

    /** The kit QR's payload as bytes, for a QR drawn in byte mode; null when no reveal is held. */
    fun qrPayload(): ByteArray? = qr

    /**
     * The QR payload of [kit]'s reveal, the array the hold wipes; null unless the reveal held is [kit]'s and [kit] may be
     * read now (the kit under the clock, not covered, the app on show, the model not ended). Reads nothing of the engine.
     */
    internal fun qrPayloadFor(kit: KitScreen): ByteArray? = if (shows(kit)) qr else null

    /**
     * The reveal held is [kit]'s and [kit] may be read now (the kit under the clock, not covered, the app on show, the
     * model not ended), asked of the model at this call. Reads nothing of the engine.
     */
    internal fun shows(kit: KitScreen): Boolean = revealedFor === kit && mayRead(kit)

    /** The date printed on the kit, unix milliseconds; null when no reveal is held. */
    val madeAtMs: Long? get() = madeAt

    /** The engine's line naming the account's ID, for the kit's page; null when no reveal is held. */
    val accountIdLine: CopyLine? get() = idLine

    /** The confirm step of [kit] is on show: its fields start empty, one per group to type. Nothing for a kit that may not be shown. */
    fun startTyping(kit: KitScreen) {
        if (typingFor === kit) return
        wipeTyped()
        if (!mayRead(kit)) return
        typingFor = kit
        typedNow = arrayOfNulls(kit.groupsToType.size)
        changed()
    }

    /**
     * Field [i] of [kit]'s confirm step now holds [chars]; the hold takes the array as its own and wipes the one it
     * replaces. Nothing for a kit no longer being typed (a lock overtook the keystroke): [chars] is wiped then.
     */
    fun type(kit: KitScreen, i: Int, chars: CharArray) {
        if (typingFor !== kit || i !in typedNow.indices || !mayRead(kit)) {
            chars.fill(ZERO)
            return
        }
        typedNow[i]?.let { if (it !== chars) it.fill(ZERO) }
        typedNow[i] = chars
        changed()
    }

    /** What field [i] holds now; null when nothing is typed there or nothing is being typed. */
    fun typed(i: Int): CharArray? = typedNow.getOrNull(i)

    /** Everything held is zeroed in place and let go of; the reveal and the typed fields alike. */
    fun wipe() {
        val had = revealedFor != null || groups.isNotEmpty() || qr != null || typingFor != null
        for (g in groups) g.fill(ZERO)
        groups = emptyArray()
        qr?.fill(0)
        qr = null
        madeAt = null
        idLine = null
        revealedFor = null
        wipeTyped()
        if (had) changed()
    }

    /**
     * The kit on show is now [onShow] (null: none): what is held of any other kit screen object (a reveal after its
     * step changed, the fields of a confirm step that was answered) is wiped.
     */
    internal fun follow(onShow: KitScreen?) {
        if (revealedFor != null && revealedFor !== onShow) {
            val typing = typingFor
            val typed = typedNow
            typingFor = null
            typedNow = emptyArray()
            wipe()
            typingFor = typing
            typedNow = typed
        }
        if (typingFor != null && typingFor !== onShow) {
            wipeTyped()
            changed()
        }
    }

    private fun wipeTyped() {
        for (t in typedNow) t?.fill(ZERO)
        typedNow = emptyArray()
        typingFor = null
    }

    /**
     * The groups typed for [kit], as the engine's confirm takes them (it compares text): made at the call and handed
     * straight to it, never kept here. Null unless every field of [kit] holds something.
     */
    internal fun typedGroups(kit: KitScreen): List<String>? {
        if (typingFor !== kit || typedNow.isEmpty() || !mayRead(kit)) return null
        if (typedNow.any { it == null || it.isEmpty() }) return null
        return typedNow.map { it!!.concatToString() }
    }

    private companion object {
        val ZERO: Char = 0.toChar()
    }
}
