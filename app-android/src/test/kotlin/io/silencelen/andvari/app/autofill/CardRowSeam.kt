package io.silencelen.andvari.app.autofill

import android.content.Context
import android.service.autofill.FillResponse
import io.silencelen.andvari.core.app.content.VaultContent

/**
 * THE seam for the card row tests: the only place they name the product code that a card row's fix changes. Each
 * entry says what it means and what it calls today; the lines marked "moves" are the only lines the fix changes, so
 * the tests' assertions never move.
 */
internal object CardRowSeam {
    /**
     * MEANING: the response the service gives a form while the vault is open (the direct answer, not through andvari).
     * TODAY: DatasetBuilder.buildUnlockedResponse over ContentFill.offersFor, its last lambda reading each card's values
     * through ContentFill.release.
     * MUST BECOME: the same call, its last lambda giving each card's masked line through ContentFill.cardLine.
     */
    fun directResponse(context: Context, content: VaultContent, form: ParsedForm): FillResponse? {
        val trusted = TrustedBrowsers.isTrusted(context, form.appPackage)
        return DatasetBuilder.buildUnlockedResponse(
            context, ContentFill.offersFor(content, form, trusted), form, trusted, null, null, false,
        ) { ContentFill.cardLine(content, it) }
    }

    /**
     * MEANING: the result andvari hands back after an unlock (through andvari).
     * TODAY: DatasetBuilder.responseForUnlocked over ContentFill.offersFor, its last lambda reading each card's values
     * through ContentFill.release.
     * MUST BECOME: the same call, its last lambda giving each card's masked line through ContentFill.cardLine.
     */
    fun unlockResult(context: Context, content: VaultContent, form: ParsedForm): FillResponse? {
        val trusted = TrustedBrowsers.isTrusted(context, form.appPackage)
        return DatasetBuilder.responseForUnlocked(
            context, form, ContentFill.offersFor(content, form, trusted), null, null,
        ) { ContentFill.cardLine(content, it) }
    }

    /**
     * MEANING: the field ids a card row covers: the fields its pick may fill.
     * TODAY: the ids of the values the row carries. MUST BECOME: the row's own field ids.
     */
    fun <I> coveredIds(row: FillRow.Card<I>): List<I> =
        row.fieldIds
}
