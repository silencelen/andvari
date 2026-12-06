package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultLogState
import java.io.File
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * The iPhone's release wording check: no line the iPhone can draw may still wait for its approved words, that is, be
 * drawn as a stand-in: an [IphonePlaceholder] without words, or a line with a gloss of its own. The Gradle task `checkIphoneReleaseWording` of core runs [main]; it is a release check only, which no
 * test task and no `check` runs.
 */
internal object IphoneReleaseWording {

    /** Each of [lines] that would show a stand-in on the iPhone, as "what: kind", once. */
    fun offenders(lines: List<Pair<String, IphoneText?>>): List<String> = lines.mapNotNull { (what, text) ->
        val ph = text as? IphoneText.Ph
        if (ph == null || !ph.isPlaceholder) null else "$what: ${ph.placeholder.name}"
    }.distinct()

    /**
     * Each of [entries] whose words [wordsOf] gives none, as "IphonePlaceholder.NAME: NAME", once: drawn, it would be a
     * stand-in, whether or not [everyLine] reaches it (a rows builder draws placeholders straight from the enum).
     */
    fun wordless(entries: List<IphonePlaceholder> = IphonePlaceholder.entries, wordsOf: (IphonePlaceholder) -> String? = { it.words }): List<String> =
        entries.filter { wordsOf(it) == null }.map { "IphonePlaceholder.${it.name}: ${it.name}" }.distinct()

    /** Every offender of the release: each line of [lines] drawn as a stand-in, then each placeholder with no words ([wordless]). */
    fun releaseOffenders(lines: List<Pair<String, IphoneText?>>, wordlessEntries: List<String> = wordless()): List<String> =
        (offenders(lines) + wordlessEntries).distinct()

    /**
     * Every line the iPhone draws from the shared code: each key, each result of an intent (with and without a wait the
     * server named), each trouble, each line of the model's own, each end of a device link and each vault history state.
     */
    fun everyLine(): List<Pair<String, IphoneText?>> {
        val out = ArrayList<Pair<String, IphoneText?>>()
        for (key in CopyKey.entries) out.add("CopyKey.${key.name}" to IphoneSentences.key(key))
        for (c in resultEnums()) {
            if (c in NOT_ASKED_ON_THE_IPHONE) continue
            for (e in c.enumConstants) {
                val r = e as IntentResult
                // A kept-account refusal is said as a line of the model's own (walked below), never as the result.
                if (keptRefusal(r) != null) continue
                for (wait in WAITS) {
                    out.add("${c.simpleName}.${(e as Enum<*>).name}" to IphoneSentences.said(Said(Place(AppPhase.ENTRY, null), r, Words.ofResult(), retryAfterSeconds = wait)))
                }
            }
        }
        for (t in Trouble.entries) for (wait in WAITS) out.add("Trouble.${t.name}" to IphoneOutcomeWords.trouble(t, wait))
        val kept = MasterPasswordPrompt("bo@example.org", InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false), "mark")
        for (line in ModelLine.entries) {
            out.add("ModelLine.${line.name}" to IphoneSentences.modelLine(line, null))
            out.add("ModelLine.${line.name}" to IphoneSentences.modelLine(line, kept))
        }
        for (e in LinkDeviceEnd.entries) for (wait in WAITS) out.add("LinkDeviceEnd.${e.name}" to IphoneSentences.linkDeviceEnd(e, wait))
        for (s in VaultLogState.entries) out.add("VaultLogState.${s.name}" to IphoneSentences.vaultLogState(s))
        return out
    }

    /**
     * Result types no screen of the iPhone asks for: it offers none of the operator's tasks. Its test holds that no iPhone
     * source but the outcome tables names one, so a screen that starts asking one is walked again.
     */
    val NOT_ASKED_ON_THE_IPHONE: Set<Class<*>> = setOf(OperatorResult::class.java)

    /** Waits the server may name, in seconds: none, one, under a minute, minutes, hours. */
    private val WAITS = listOf(0, 1, 30, 90, 7_200)

    /** Every enum of the shared code's app interface that is an intent's result, read off its compiled classes. */
    private fun resultEnums(): List<Class<*>> {
        val where = File(IntentResult::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = "io/silencelen/andvari/core/app/"
        val names = if (where.isDirectory) {
            where.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }
                .map { it.relativeTo(where).invariantSeparatorsPath }.toList()
        } else {
            ZipFile(where).use { z -> z.entries().asSequence().map { it.name }.toList() }
        }
        val found = names.filter { it.startsWith(prefix) && it.endsWith(".class") && '$' !in it && "/fake/" !in it }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, IntentResult::class.java.classLoader) }
            .filter { it.isEnum && IntentResult::class.java.isAssignableFrom(it) }
            .sortedBy { it.name }
        // A walk that found nothing would pass by finding no offender.
        check(found.size >= 25) { "the walk found only ${found.map { it.simpleName }}" }
        return found
    }
}

/** Lists every line the iPhone could draw without its approved words, and fails while there is one. */
fun main() {
    val lines = IphoneReleaseWording.everyLine()
    val offenders = IphoneReleaseWording.releaseOffenders(lines)
    println("checkIphoneReleaseWording: ${lines.size} line(s) drawn and ${IphonePlaceholder.entries.size} placeholder(s), ${offenders.size} without approved words")
    offenders.forEach { println("  $it") }
    if (offenders.isNotEmpty()) {
        System.err.println("No iPhone release may be made while a line it can draw waits for its approved words.")
        exitProcess(1)
    }
}
