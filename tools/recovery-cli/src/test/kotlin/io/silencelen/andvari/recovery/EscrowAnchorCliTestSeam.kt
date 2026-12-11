package io.silencelen.andvari.recovery

/*
 * THE SEAM OF THE OPERATOR TOOL'S ANCHOR TESTS: the ONE file of these tests that names something before it exists
 * (spec 04 §4 step 0 "Reading the identity file" and step 2, the anchor as the account ID on the kit, F3).
 *
 * Every entry marked PLACEHOLDER is a guess at a name the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real value and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for this file (they are part of the tests): an entry hands a value over. Nothing here decides an outcome a test
 * asserts, and nothing here parses, hashes or re-checks a genesis or a key.
 */
internal object EscrowAnchorCliTestSeam {
    /**
     * PLACEHOLDER C1: the field of the operator's escrow download (`POST /admin/accounts/{userId}/escrow`, the
     * `--identity-file`) that carries the account's STORED genesis frame, in base64url as `users.genesis` holds it.
     * The tool makes the anchor's F3 from that genesis' `kemKey` and from nothing else in the file.
     */
    const val DOWNLOAD_GENESIS_FIELD = "genesis"

    /**
     * PLACEHOLDER C2: the verdict code the tool prints, `REFUSED (<code>)`, for an anchored run whose identity file gives
     * no F3 (a version-2 genesis, one signed by another key, another account's, one that does not read). The core opener's
     * one verdict for it (`GenesisV3TestSeam.NO_F3_ANCHOR`), as a code. Today's guess is the anchor's own verdict.
     */
    const val NO_F3_ANCHOR_CODE = "identity_fp_mismatch"
}
