package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionFill
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.app.SaveNotQueued
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.client.session.IosClocks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import platform.Foundation.NSUserDefaults
import kotlin.coroutines.cancellation.CancellationException

/**
 * The fill of the iPhone's AutoFill extension and the Safari extension's native handler, by the new path's rules: the
 * shared [ExtensionFill] over the record the app hands its extensions, the fill snapshot and the save queue in the App
 * Group, and the Face ID key wrap. It holds no token, takes no transport and sends nothing; it never writes the record,
 * never writes or deletes the fill snapshot, and never destroys a platform key (all of that is [ExtensionFill]'s). What it
 * writes to the App Group is new entries of the save queue and of the queue of uses, each sealed to the account's
 * published key.
 *
 * COMPILED, NEVER RUN: everything here compiles for both iPhone targets on Linux against Apple's interfaces; nothing of
 * it has been linked or run.
 */
class IosExtensionFill internal constructor(private val fill: ExtensionFill) {
    /** Whether a fill can start, and for whom, before any prompt ([ExtensionFill.availability]). */
    fun availability(): ExtensionAvailability = fill.availability()

    /** The gates, then the Face ID prompt over the record's key, then the fill snapshot opened in memory ([ExtensionFill.unlock]). */
    @Throws(CancellationException::class)
    suspend fun unlock(): ExtensionUnlock = fill.unlock()

    /**
     * As [unlock], for a release that names its login: the Face ID prompt names [name], cut to one short line, and a name
     * with nothing left to show is refused before any prompt ([ExtensionFill.unlockNaming]). [name] is passed as the
     * caller gave it; the caller checks it against the item once the fill is open.
     */
    @Throws(CancellationException::class)
    suspend fun unlockNaming(name: String): ExtensionUnlock = fill.unlockNaming(name)

    /** The sentence to say for a refused [gate] ([IosExtensionWords]). */
    fun wordsForGate(gate: ExtensionGate): String = IosExtensionWords.of(gate)

    /** The sentence to say for an unlock's answer; null where it needs none ([IosExtensionWords]). */
    fun wordsForUnlock(unlock: ExtensionUnlock): String? = IosExtensionWords.of(unlock)

    /** The sentence to say for an availability; null while a fill may start ([IosExtensionWords]). */
    fun wordsForAvailability(availability: ExtensionAvailability): String? = IosExtensionWords.of(availability)

    /** The logins, those matching one of [hosts] first; empty while not open. */
    fun logins(hosts: List<String>): List<FillLogin> = fill.logins(hosts)

    /** Whether [itemId] is a login for one of the service [identifiers]: asked before a suggestion's record is filled. False while not open. */
    fun matches(itemId: String, identifiers: List<String>): Boolean = fill.matches(itemId, identifiers)

    /** The user name and password of login [itemId]; null while not open or when there is no such login. */
    fun credential(itemId: String): FillCredential? = fill.credential(itemId)

    /** The payment cards (names and masked lines only); empty while not open. */
    fun cards(): List<FillCard> = fill.cards()

    /** One stored field of card [itemId], or null while not open or when it has none. */
    fun cardField(itemId: String, field: String): String? = fill.cardField(itemId, field)

    /** The current one-time code of [itemId]; null while not open or when it has none. */
    fun oneTimeCode(itemId: String): String? = fill.oneTimeCode(itemId)

    /**
     * Queue a login the system asked this extension to save: sealed to the account's published key, an entry of its own,
     * for the app to show and import at its next unlock ([ExtensionFill.queueSave]). Needs no unlock and sends nothing.
     */
    fun queueSave(site: String, username: String, password: String): SaveQueued = fill.queueSave(site, username, password, SOURCE)

    /**
     * As [queueSave], answering why nothing was queued ([ExtensionFill.queueSaveOrWhy]): null once queued, else the
     * reason, whose sentence is [IosExtensionWords.of].
     */
    fun queueSaveOrWhy(site: String, username: String, password: String): SaveNotQueued? = fill.queueSaveOrWhy(site, username, password, SOURCE)

    /**
     * Queue a use of [itemId], filled now, for the app to record at its next read of the queues ([ExtensionFill.queueUse]):
     * only while open and for an item the open copy holds. True once written. Never throws, and the fill never waits on
     * it or changes with it.
     */
    fun queueUse(itemId: String): Boolean = fill.queueUse(itemId)

    /** End the fill: the snapshot's items are let go, and an unlock whose prompt is up keeps nothing. Idempotent. */
    fun close() = fill.close()

    companion object {
        /** What a queued save names as where it was caught, as the extensions have always named it. */
        private const val SOURCE = "autofill"

        /**
         * The entry of an extension's process over the shipping layout ([IosAppLayout.shipping]), or null where the
         * layout has no group folder (the App Group is not provisioned) or anything fails. It builds no engine, opens no
         * database, takes no transport and reads no token.
         */
        fun shipping(): IosExtensionFill? = runCatching { over(IosAppLayout.shipping()) }.getOrNull()

        /**
         * The origin of the server the app uses, as the app published it in its App Group's suite ([GroupServerShare]);
         * null with no group, when none is published, or on any fault. For the Safari extension's native handler.
         */
        fun appServer(): String? = serverOver { IosAppLayout.shipping() }

        /**
         * Whether andvari is the enabled AutoFill provider, as the app last wrote it into its App Group's suite; false with
         * no group, when never written, or on any fault.
         */
        fun providerEnabled(): Boolean = providerFlagOver { IosAppLayout.shipping() }

        /**
         * The folder of the save queue the app reads ([IosAppLayout.saveQueueDir]: its published key `key.json` and the
         * entries `q-<id>.json`), as a path; null with no group folder or on any fault. The folder may not exist yet.
         */
        fun savesFolder(): String? = savesFolderOver { IosAppLayout.shipping() }

        internal fun serverOver(layout: () -> IosAppLayout): String? = runCatching { serverIn(layout()) }.getOrNull()

        internal fun providerFlagOver(layout: () -> IosAppLayout): Boolean = runCatching { providerFlagIn(layout()) }.getOrDefault(false)

        internal fun savesFolderOver(layout: () -> IosAppLayout): String? = runCatching { savesFolderIn(layout()) }.getOrNull()

        internal fun serverIn(layout: IosAppLayout): String? {
            val suite = layout.groupSuite ?: return null
            return UserDefaultsPrefs(suite).getString(IosAppLayout.SERVER_KEY)
        }

        internal fun providerFlagIn(layout: IosAppLayout): Boolean {
            val suite = layout.groupSuite ?: return false
            return NSUserDefaults(suiteName = suite).boolForKey(IosAppLayout.PROVIDER_FLAG_KEY)
        }

        internal fun savesFolderIn(layout: IosAppLayout): String? = layout.saveQueueDir

        /**
         * The entry over [layout]'s group folder: the record, the fill snapshot, the save queue and the queue of uses with
         * the protection classes the app gives them, the extensions' Face ID key wrap ([IosAppSeam.extensionFaceIdKeyWrap])
         * with the app's words, and one crypto provider shared by the wrap and the fill. Null with no group folder or on a
         * fault.
         */
        internal fun over(layout: IosAppLayout): IosExtensionFill? {
            val record = layout.fillUnlockPath ?: return null
            val snapshot = layout.fillSnapshotPath ?: return null
            val saves = layout.saveQueueDir ?: return null
            val uses = layout.useQueueDir ?: return null
            return runCatching { built(layout, record, snapshot, saves, uses) }.getOrNull()
        }

        private fun built(layout: IosAppLayout, record: String, snapshot: String, saves: String, uses: String): IosExtensionFill {
            val crypto = createCryptoProvider()
            return IosExtensionFill(
                ExtensionFill(
                    crypto = crypto,
                    record = FileFillUnlock(record, FileClasses.OPEN_OR_NEW),
                    fill = FileFillSnapshots(snapshot, FileClasses.OPEN_OR_NEW),
                    saves = FileSaveQueue(saves),
                    wrap = IosAppSeam.extensionFaceIdKeyWrap(layout, crypto, IosHostChoices::faceIdWords),
                    clocks = IosClocks,
                    uses = FileSaveQueue(uses),
                ),
            )
        }
    }
}
