package io.silencelen.andvari.app.passkey

// The tests' copy of the closed-test decision in app-android/build.gradle.kts: the text between the two marks is the
// build's own, character for character (ClosedTestBuildFileTest compares them), so the copy the tests call is the copy
// the build runs.

// BEGIN closedTestPasskeysDecision
/**
 * The closed-test mode's answer for one command line: [closedTestBundle] when the command line asks for the closed-test
 * app bundle (the passkey provider on, and the closed-test mark beside the switch, in the release variant only),
 * [refusal] (one line) when it names the mode in any other way, neither when it does not name the mode at all.
 */
class ClosedTestPasskeysAnswer(val closedTestBundle: Boolean, val refusal: String?)

/**
 * The closed-test mode, decided from the build's own command line alone: [projectProperties] (the -P properties),
 * [taskNames] (the tasks asked for) and [excludedTaskNames] (the tasks left out with -x). It makes the closed-test
 * bundle only when the mode's property, with the value true, is the one -P of the command line, the one task is the
 * release bundle of this app spelt in full, and nothing is left out. Every other command line that names the property
 * is refused, so the mode never rides along with the testers' property, another task or a skipped check.
 */
fun closedTestPasskeysDecision(
    projectProperties: Map<String, String>,
    taskNames: List<String>,
    excludedTaskNames: Set<String>,
): ClosedTestPasskeysAnswer {
    val mode = "andvari.closedTestPasskeys"
    val task = ":app-android:bundleRelease"
    if (!projectProperties.containsKey(mode)) return ClosedTestPasskeysAnswer(false, null)
    val alone = projectProperties.size == 1 && projectProperties[mode] == "true"
    if (alone && taskNames == listOf(task) && excludedTaskNames.isEmpty()) return ClosedTestPasskeysAnswer(true, null)
    return ClosedTestPasskeysAnswer(
        false,
        "-P$mode=true makes the closed-test app bundle only: give it as the one -P, with exactly the task $task and no -x",
    )
}
// END closedTestPasskeysDecision
