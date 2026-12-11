package io.silencelen.andvari.server

/*
 * THE SEAM OF THE LINK AND ACCOUNT-STATE SIZE TESTS (server): the server's limits that change when links carry keys and
 * contacts keep them (spec 01 §6.9, server limits 2 and 7; spec 03 §3, §14.3, §15.2, §15.4). Each entry exists today and
 * names the constant or function a route reads; if the change renames or moves one, the right-hand side is aligned here and
 * nothing else changes. Each entry says what it must MEAN; a real API that cannot keep that meaning is a question for a
 * written security review, not an edit.
 */
internal object LinksV3ServerTestSeam {
    /** EXISTS TODAY (C1): the cap, in characters, on a link offer at create, an answer at answer, and a register link's answer at register. */
    val linkEnvelopeChars: Int get() = Caps.LINK_ENVELOPE

    /** EXISTS TODAY (C2): `ACCOUNT_STATE_SEALED_MAX`, in characters, on `GET`/`PUT /account/state` and inside `PUT /account/recovery`. */
    val accountStateSealedMax: Int get() = Items.ACCOUNT_STATE_SEALED_MAX

    /** EXISTS TODAY (C3): the request-body cap, in bytes, the server applies to [path] before routing (null: no cap). */
    fun bodyCap(path: String): Long? = bodyCapBytes(path)
}
