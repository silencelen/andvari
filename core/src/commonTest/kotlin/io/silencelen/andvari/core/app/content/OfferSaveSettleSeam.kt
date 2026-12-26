package io.silencelen.andvari.core.app.content

/**
 * The names the scenes of the settle of the weak-password offer's save whose answer was lost take from the code (the
 * settle: at the next sync that reaches the server, that save ends by the server's row, or its put is sent again as it
 * was sent): the put the content keeps of that save, and this device's id on the server. Only the right-hand side of an
 * entry may be replaced, by a call that keeps what the entry says it MEANS. An entry never filters, retries, sends or
 * repairs anything.
 */
internal object OfferSaveSettleSeam {
    /**
     * The change id of the put the content keeps, as it was sent, of the offer's save of the login [itemId] whose answer
     * was lost and whose end it has not told: the put the settle sends again. Null where it keeps no such put.
     */
    fun keptChangeId(c: EngineVaultContent, itemId: String): String? = c.offerKeptChangeId(itemId)

    /**
     * This device's session takes another device id, as a sign-in after the server revoked this device does: a put the
     * content keeps was sent under an id this session no longer has. Nothing else changes: the same account, keys and
     * copy.
     *
     * The beds carry DEVICE_ID (EditorDraftBed's companion; the engine each bed's content() builds holds it, at every
     * unlock), so the kept put went under DEVICE_ID. Its first line sets an id that its second replaces at once: the
     * second gives the bed's first engine (b.r.engine) another id. A settle on that engine then sends nothing again
     * (the put's id is not this session's: UNSETTLED_LASTING). An engine a later unlock builds holds DEVICE_ID again.
     */
    fun takeAnotherDeviceId(b: EditorDraftBed): Unit = run {
        b.r.engine.sendDevice = { "the device id this session had" }
        b.r.engine.sendDevice = { "the device id a sign-in after a revocation gives" }
    }
}
