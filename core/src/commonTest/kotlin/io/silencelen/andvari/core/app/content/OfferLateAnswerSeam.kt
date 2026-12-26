package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult

/**
 * The names the scenes of the weak-password offer's save whose answer was lost to a timeout ([OfferLateArrivalEndsOnceTest])
 * take from the code: how the offer's page and the content tell which way that save went, and the line that says it
 * still waits. Only the right-hand side of an entry may be replaced, by a call that keeps what the entry says it MEANS.
 * An entry never filters, retries, sends or repairs anything: what the page and the content show is its answer.
 *
 * An entry marked PLACEHOLDER answers what the code answers today, where the thing it reads does not exist yet.
 */
internal object OfferLateAnswerSeam {
    /** What one telling of the offer's save means. Every meaning but [WAITING] is an end. */
    enum class Meaning {
        /** The made password is stored, and the login's password is to be changed on the site. */
        SAVED,

        /** Nothing was stored: the login keeps the password it had. */
        NOT_SAVED,

        /** This device could not learn from the server whether the made password was stored. */
        MAY_HAVE_BEEN_SAVED,

        /** Not an end: the save's answer was lost, and this device does not know its end yet. */
        WAITING,
        ;

        /** Whether this meaning tells how the save ended. */
        val isEnd: Boolean get() = this != WAITING
    }

    /** One telling: [key] names that one telling, the same on every read of it. */
    data class Told(val key: String, val meaning: Meaning)

    /** Every end of the offer's save of the login named [name] that the notice on show in [state] tells now, in order. */
    fun notices(state: ContentState, name: String): List<Told> =
        OfferSaveEndSeam.toldNamedOrNameless(state, name).map { Told(it.key, meaningOf(it.end)) }

    /**
     * The line that says the offer's save of the login named [name] still waits for its end, as the notice on show in
     * [state] tells it now.
     */
    fun waitingTold(state: ContentState, name: String): List<Told> =
        if (state.noticeKind != ContentNoticeKind.LOCK || state.noticeToken == null) emptyList()
        else state.lockCut.mapIndexedNotNull { i, c ->
            if (c.kind == LockCutKind.OFFER_WAITING && c.name == ItemText.label(name)) Told("waiting:${state.noticeToken}:$i", Meaning.WAITING) else null
        }

    /**
     * What the offer's own page tells of its save, from the save's [answer]: [tokenBefore] is the notice's token just
     * before the save, [after] the content's state just after it. Null where the page says nothing.
     *
     * The apps' reading (takeNewPasswordOffer in Android's and desktop's VaultHealthScreens.kt, the iPhone's
     * offerAnswered in IphoneTrustModel.kt): a NotDone with no message says nothing, null (the content says the end);
     * every other answer but Ok goes down the failure road, NOT_SAVED; an Ok that raised a new notice of a change that
     * waits is followed by the site step alone, WAITING; any other Ok, SAVED.
     */
    fun toldByThePage(answer: ActionResult, tokenBefore: Long?, after: ContentState): Meaning? = when {
        answer is ActionResult.NotDone && answer.message == null -> null
        answer !is ActionResult.Ok -> Meaning.NOT_SAVED
        after.noticeKind == ContentNoticeKind.QUEUED && after.noticeToken != tokenBefore -> Meaning.WAITING
        else -> Meaning.SAVED
    }

    private fun meaningOf(end: OfferSaveEndSeam.End): Meaning = when (end) {
        OfferSaveEndSeam.End.SAVED -> Meaning.SAVED
        OfferSaveEndSeam.End.NOT_SAVED -> Meaning.NOT_SAVED
        OfferSaveEndSeam.End.MAY_HAVE_BEEN_SAVED -> Meaning.MAY_HAVE_BEEN_SAVED
    }
}
