package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Removing a member asks first with a question that names the person, as the role change's question does; the warning
 * stays the line under it, and Cancel comes first, before moving everything.
 */
class RemoveMemberAsksByNameTest {
    private val ask = "Remove {0} from this vault?"

    private fun src(): String = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultScreens.kt").readText()

    @Test
    fun theQuestionNamesThePersonTheWayTheRoleChangeDoes() {
        val key = Placeholder.entries.single { it.name == "VAULT_REMOVE_MEMBER_ASK" }
        assertEquals(ask, key.words)
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.MEMBERS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }, { false }, {})
        m.onSnapshot(api.snapshot)
        val bo = assertNotNull(assertNotNull(api.snapshot.account).members).members.first { (it.who as? PersonName.Contact)?.label == "Bo" }
        assertEquals(ask.replace("{0}", personLine(bo.who).shown()), UiText.ph(key, personLine(bo.who).shown()).shown())
    }

    @Test
    fun theDialogHasTheQuestionAsTitleTheWarningUnderItAndCancelFirst() {
        val page = src()
        val dialog = page.substringAfter("internal fun RemoveMemberDialog(", "").substringBefore("\n}\n")
        assertTrue(dialog.isNotEmpty(), "the remove question is its own dialog")
        assertTrue(dialog.contains("onDismissRequest = onCancel,"), "a dismiss is Cancel")
        assertTrue(dialog.contains("title = { Say(UiText.ph(Placeholder.VAULT_REMOVE_MEMBER_ASK, personLine(member.who).shown())) }"), "the question names the person")
        assertTrue(dialog.contains("text = { Say(CopyKey.REMOVE_MEMBER_WARNING) }"), "the warning is the line under it")
        val cancel = dialog.indexOf("TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) }")
        val move = dialog.indexOf("TextButton(onClick = onMove) { Say(CopyKey.MOVE_EVERYTHING) }")
        assertTrue(cancel >= 0 && move > cancel, "Cancel comes first, then moving everything")
        assertTrue(dialog.contains("TextButton(onClick = onRemove) { Say(Placeholder.VAULT_REMOVE_MEMBER) }"), "only the question's own button removes")
        assertTrue(
            page.contains("RemoveMemberDialog(m, onCancel = { removing = null }, onMove = { removing = null; moveEverythingRemoving(model, m) }) { removing = null; model.run({ vaults.removeMember(m) }) }"),
            "the page opens the question and acts only on its answers",
        )
    }
}
