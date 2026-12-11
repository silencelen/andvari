package io.silencelen.andvari.server

import java.sql.Connection

/*
 * THE SEAM OF THE VERSION-3 GENESIS TESTS (server): the ONE file of the server tests that names an API before it exists
 * (spec 03 §14.3 step 7, §18.6; spec 01 §5.6 "the server's own short form ... which it computes from the stored genesis").
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds or changes. Whoever builds it replaces the RIGHT-HAND
 * SIDE of a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it
 * must MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests):
 * - An entry hands a value over or makes one call. Nothing here decides an outcome a test asserts.
 * - Nothing here parses, hashes or re-checks a genesis before it reaches the product.
 * - The lists below are closed. A name or file added to one is a change of the tests, and needs a written security review
 *   like any assertion; renaming is an alignment.
 */
internal object GenesisV3ServerTestSeam {
    /**
     * PLACEHOLDER S1: the server's account ID of an account, from its STORED genesis as `users.genesis` holds it (the
     * base64url text of the frame): `IdentityF3.shortForm(IdentityF3.fromEkHash(identityKey, kemKey, empty place))` of a
     * version-3 genesis, the same 32 hex characters the account's own devices show. For anything else (a version-2
     * genesis with no identity step, a genesis that does not parse, a filled `pqSig`): exactly [NO_ACCOUNT_ID]. Every
     * caller (the new-device and settings notices, the operator's delete notice and recovery list, the sign-up notice,
     * the account deletion notice) gives this value.
     */
    fun accountIdOfStoredGenesis(genesisB64: String): String = Mail.accountId(genesisB64)

    /**
     * PLACEHOLDER S2: the server's one fixed answer for an account that has no F3 it can name (a version-2 genesis with no
     * identity step). Never empty, one line, never 32 hex, never what any compare of an account ID could take for a match.
     * Today's guess is the default the account ID already falls back to (`Mail.accountId`'s `"unknown"`).
     */
    val NO_ACCOUNT_ID: String = "unknown"

    /** EXISTS TODAY (S3): the account ID of [userId] as the account deletion's notice takes it (`SessionViews.accountIdOf`). */
    fun accountIdOfUser(c: Connection, userId: String): String? = accountIdOf(c, userId)

    /**
     * PLACEHOLDER N1: the names, as written at a call site in server/src/main, of the calls that make an account ID. The
     * source guard holds that none of them is ever handed an identity key. A name the change adds goes here; one it removes
     * comes off (both with a written security review).
     */
    val ACCOUNT_ID_CALLS: List<String> = listOf("Mail.accountId", "accountIdOf")

    /**
     * The server files whose notices or rows carry an account ID (spec 03 §18.6, spec 01 §5.6). Each must still make it
     * through one of [ACCOUNT_ID_CALLS]. Closed list.
     */
    val ACCOUNT_ID_CALLERS: List<String> = listOf(
        "server/src/main/kotlin/io/silencelen/andvari/server/AuthRoutes.kt",
        "server/src/main/kotlin/io/silencelen/andvari/server/Operator.kt",
        "server/src/main/kotlin/io/silencelen/andvari/server/Signup.kt",
        "server/src/main/kotlin/io/silencelen/andvari/server/SessionViews.kt",
        "server/src/main/kotlin/io/silencelen/andvari/server/AccountDelete.kt",
    )
}
