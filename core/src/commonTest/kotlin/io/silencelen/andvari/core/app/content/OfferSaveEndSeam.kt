package io.silencelen.andvari.core.app.content

/**
 * The names the tests of the weak-password offer's save cut short by a lock ([OfferSaveCutAtItsPutEndsOnceTest]) take
 * from the code: how the content tells which way the offer's save of a login ended. Only the right-hand side of an
 * entry may be replaced, by a call that keeps what the entry says it MEANS. An entry never filters, retries, sends or
 * repairs anything: what the content shows is its answer.
 *
 * An entry marked PLACEHOLDER answers what the code answers today, where the thing it reads does not exist yet.
 */
internal object OfferSaveEndSeam {
    /** The ways the offer's save can end, each as the content tells it. */
    enum class End {
        /** The made password is stored, and the login's password is to be changed on the site. */
        SAVED,

        /** Nothing was stored: the login keeps the password it had. */
        NOT_SAVED,

        /** This device could not learn from the server whether the made password was stored. */
        MAY_HAVE_BEEN_SAVED,
    }

    /** One telling of an end: [key] names that one telling, the same on every read of it. */
    data class Told(val key: String, val end: End)

    /**
     * Every end of the offer's save of the login named [name] that [state] tells now, in order: in the notice on show,
     * with the lock's notes it carries ([ContentState.lockCut]): the offer's ends named by the login's label
     * ([ItemText.label]), [LockCutKind.OFFER_SAVED] as [End.SAVED], [LockCutKind.OFFER_NOT_SAVED] as [End.NOT_SAVED] and
     * [LockCutKind.OFFER_UNKNOWN] as [End.MAY_HAVE_BEEN_SAVED].
     */
    fun told(state: ContentState, name: String): List<Told> {
        val token = state.noticeToken ?: return emptyList()
        val label = ItemText.label(name)
        return state.lockCut.withIndex().mapNotNull { (i, cut) ->
            val end = when (cut.kind) {
                LockCutKind.OFFER_SAVED -> End.SAVED
                LockCutKind.OFFER_NOT_SAVED -> End.NOT_SAVED
                LockCutKind.OFFER_UNKNOWN -> End.MAY_HAVE_BEEN_SAVED
                else -> null
            }
            if (end != null && cut.name == label) Told("notice $token, note $i", end) else null
        }
    }

    /**
     * Every end of the offer's save of the login named [name] that [state] tells now, as [told] reads them, plus the
     * offer's ends it tells nameless ([LockCut.named] false), in order: a cut told from the record at rest after a
     * process end carries no name, so a nameless end is read as this login's.
     */
    fun toldNamedOrNameless(state: ContentState, name: String): List<Told> {
        val token = state.noticeToken ?: return emptyList()
        val label = ItemText.label(name)
        return state.lockCut.withIndex().mapNotNull { (i, cut) ->
            val end = when (cut.kind) {
                LockCutKind.OFFER_SAVED -> End.SAVED
                LockCutKind.OFFER_NOT_SAVED -> End.NOT_SAVED
                LockCutKind.OFFER_UNKNOWN -> End.MAY_HAVE_BEEN_SAVED
                else -> null
            }
            if (end != null && (cut.name == label || !cut.named)) Told("notice $token, note $i", end) else null
        }
    }
}
