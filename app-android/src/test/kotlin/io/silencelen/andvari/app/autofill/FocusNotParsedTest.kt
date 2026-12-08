package io.silencelen.andvari.app.autofill

import android.content.Context
import android.view.autofill.AutofillId
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.FieldKind
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * When the field in focus is not one of the parsed fields (a field the parser does not classify, such as a server
 * address or a search box, or a browser's own view), the service still answers with the form's parsed fields and its
 * log line says FOCUS_NOT_PARSED, with the package and no field id. The platform keeps one answer for its fill
 * session and shows its rows on every view the answer names, so the login fields keep their rows when the person
 * moves to them. A null answer would end that session for every field of the screen. A request with no parsed field
 * still gets no answer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FocusNotParsedTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val lines = mutableListOf<String>()
    private lateinit var keptSink: (String) -> Unit
    private var nextId = 7100

    @Before
    fun catchLines() {
        keptSink = FillLog.sink
        FillLog.sink = { lines += it }
    }

    @After
    fun putBack() {
        FillLog.sink = keptSink
    }

    private fun f(id: String, kind: FieldKind) = FieldOf(id, kind, null)

    private fun id(): AutofillId =
        AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    /** The form Edge's request parsed: four of Edge's own views, and the page's field in focus. */
    private fun edgeAnswerShape(pkg: String) = FormOf(
        listOf(f("1073741895", FieldKind.USERNAME), f("1073741965", FieldKind.PASSWORD), f("1073741966", FieldKind.USERNAME), f("1073741967", FieldKind.PASSWORD)),
        pkg,
        focusedId = "0:i53",
    )

    /**
     * The platform's side, as a test can hold it: one answer for the fill session, asked for at the first focus,
     * and its rows shown on any later focus the answer names, with no new request. Bounded by the focus list.
     */
    private class PlatformSession<I> {
        var requests = 0
        private var answered: List<I>? = null
        private var ended = false

        /** The views a focus shows rows on, or null when nothing shows there. */
        fun focus(on: I, form: FormOf<I>): List<I>? {
            if (ended) return null
            if (requests == 0) {
                requests++
                answered = form.copy(focusedId = on).answerIds
                if (answered == null) ended = true
            }
            return answered?.takeIf { on in it }
        }
    }

    @Test
    fun aFocusOutsideTheParsedFieldsIsNotParsed() {
        assertFalse(edgeAnswerShape("com.microsoft.emmx").focusParsed)
        assertFalse(edgeAnswerShape("com.sec.android.app.sbrowser").focusParsed)
    }

    @Test
    fun anUnknownFocusIsNotParsed() {
        assertFalse(FormOf(listOf(f("user", FieldKind.USERNAME)), "com.example.shop", focusedId = null).focusParsed)
    }

    @Test
    fun aFocusOnALoginOrACardFieldIsParsed() {
        assertTrue(FormOf(listOf(f("user", FieldKind.USERNAME), f("pass", FieldKind.PASSWORD)), "com.example.shop", focusedId = "pass").focusParsed)
        assertTrue(FormOf(emptyList(), "com.example.shop", ccFields = listOf(f("pan", FieldKind.CC_NUMBER)), focusedId = "pan").focusParsed)
    }

    @Test
    fun aFirstFocusOnAnUnclassifiedFieldLeavesTheUsernameItsRows() {
        val form = FormOf(listOf(f("user", FieldKind.USERNAME), f("pass", FieldKind.PASSWORD)), "com.example.mail")
        val session = PlatformSession<String>()
        assertNull(session.focus("server-address", form), "no row on the unclassified field itself")
        assertEquals(listOf("user", "pass"), session.focus("user", form), "the username shows the kept answer's rows")
        assertNotNull(session.focus("pass", form), "and so does the password")
        assertEquals(1, session.requests, "one answer for the whole session, as the platform keeps it")
    }

    @Test
    fun aRequestWithNoParsedFieldsStillGetsNoAnswer() {
        assertNull(FormOf(emptyList<FieldOf<String>>(), "com.example.mail", focusedId = "search").answerIds)
        val svc = serviceSource()
        val check = svc.indexOf("if (!form.fillable) {")
        assertTrue(check > 0, "the service checks for parsed fields")
        val block = svc.substring(check, svc.indexOf("}", check))
        assertTrue(block.contains("AutofillDebugLog.FillReason.NO_FIELDS") && block.contains("return null"), "no field, no answer")
    }

    @Test
    fun aFocusOutsideTheParsedFieldsIsLoggedAndTheFormIsStillAnswered() {
        val svc = serviceSource()
        val check = svc.indexOf("if (!form.focusParsed) {")
        assertTrue(check > 0, "the service checks the focus")
        val block = svc.substring(check, svc.indexOf("}", check))
        assertTrue(block.contains("trace.finish(ctx, AutofillDebugLog.FillReason.FOCUS_NOT_PARSED)"), "the reason is logged")
        assertFalse(block.contains("return"), "the request is still answered")
        assertTrue(check < svc.indexOf("lockedResponse(form, inlineRequest, trusted)"), "before the unlock row")
        assertTrue(check < svc.indexOf("DatasetBuilder.buildUnlockedResponse("), "before any filled row")
        assertTrue(check > svc.indexOf("StructureParser.parse(structure, fillContext.focusedId)"), "on the form just parsed")
        assertTrue(check > svc.indexOf("if (!form.fillable) {"), "after the no-field check")
    }

    @Test
    fun theLogLineNamesTheReasonAndThePackageOnly() {
        for (pkg in listOf("com.microsoft.emmx", "com.sec.android.app.sbrowser")) {
            lines.clear()
            val trace = AutofillDebugLog.FillTrace(origin = "service", clock = { 500L })
            trace.pkg = pkg
            val form = ParsedForm(listOf(FieldOf(id(), FieldKind.USERNAME, null, isHtml = true), FieldOf(id(), FieldKind.PASSWORD, null, isHtml = true)), pkg, focusedId = id())
            trace.setForm(form)
            trace.setTrust(ctx, form)
            trace.finish(ctx, AutofillDebugLog.FillReason.FOCUS_NOT_PARSED)
            assertEquals(listOf("answer origin=service reason=FOCUS_NOT_PARSED pkg=$pkg trust=NO_PIN_DIGEST fields=2 datasets=-1 ms=0"), lines)
        }
    }

    private fun serviceSource(): String = File("src/main/kotlin/io/silencelen/andvari/app/autofill/AndvariAutofillService.kt").readText()
}
