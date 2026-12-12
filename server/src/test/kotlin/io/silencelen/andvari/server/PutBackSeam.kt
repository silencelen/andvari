package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import java.io.File

/**
 * The one place where the tests of a put-back database meet the server's own names. The tests in `PutBack*Test.kt` and
 * the support in `PutBackWorld.kt` call only what is here, the existing test kit and the product's public commands, so
 * a server change that names a folder, a line or a setting differently changes this file alone.
 *
 * Rules for this file: replace only the body of an entry, and keep what its comment says the entry MEANS. An entry
 * never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object PutBackSeam {
    // ---------------------------------------------------------------------------------------------------------------
    // Another instance, and the settings that tie a database to this one
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Another instance of this same build: a new server folder whose database was made by the product's own setup run
     * under an `andvari.env` of its own (its own random secrets), with the same origin, kind and recovery setting as
     * [BackupFixture.server] gives, so that only the tie between a database and its instance tells the two apart. It
     * must stay a run of the product's setup: never a copy of this instance's files, never a database written by hand.
     * Today: a second [BackupFixture.server].
     */
    fun anotherInstance(): BackupFixture.Server = BackupFixture.server()

    /**
     * PLACEHOLDER. Rewrites in the settings file [env], with a new random value, exactly the secret the stored tie
     * between a database and its instance is keyed with, and no other line: the same database under a changed
     * `andvari.env`. The tie is keyed with `ANDVARI_ENUM_SECRET` (over the instance's origin, whose change the card
     * tests cover). Today no tie exists. It must stay the one keyed secret; it must never also change a secret the
     * guide lets the operator rotate (those are the control [rotatableSecrets]).
     */
    fun changeTheTiedSettings(env: File) {
        HostCli.editEnvFile(env, mapOf("ANDVARI_ENUM_SECRET" to Bytes.toB64(TestKit.crypto.randomBytes(32))))
    }

    /**
     * The secrets of `andvari.env` the self-hosting guide lets the operator change on a server that is already set up,
     * none of which the tie is keyed with: the sign-up secret (a new one only fails the codes in flight) and the mail
     * passwords. A change of all of them must leave the restore and the start working. It must list every such secret
     * the guide names, and never the one the tie is keyed with.
     */
    val rotatableSecrets: List<String> = listOf("ANDVARI_SIGNUP_SECRET", "ANDVARI_SMTP_PASS", "ANDVARI_GRAPH_CLIENT_SECRET")

    /**
     * PLACEHOLDER. Whether the refusal [line] says that the database belongs to another instance, naming the tie as the
     * field that differs. Today no line of the server says it. It must become the test of the words the change's
     * refusal uses for that field (one fixed phrase is best); it must never accept a line that does not name the tie.
     */
    fun namesTheTie(line: String): Boolean = line.contains(InstanceTie.ANOTHER_SERVER)

    /** A field of the newest stored card that must equal the instance's settings: the setting that holds it, and the words a refusal may use for it. */
    enum class CardField(val setting: String, val words: List<String>) {
        ORIGIN("ANDVARI_CANONICAL_ORIGIN", listOf("andvari.env sets ANDVARI_CANONICAL_ORIGIN=")),
        KIND("ANDVARI_INSTANCE_KIND", listOf("andvari.env sets ANDVARI_INSTANCE_KIND=")),
        RECOVERY_FP("ANDVARI_RECOVERY_FINGERPRINT", listOf("andvari.env sets ANDVARI_RECOVERY_FINGERPRINT=", "andvari.env sets no ANDVARI_RECOVERY_FINGERPRINT")),
    }

    /**
     * PLACEHOLDER (the words). Whether the refusal [line] names [field] as the one that differs: it holds one of the
     * field's words and names the setting of no other field. It must become the test of the words the change's line
     * uses for each field; it must never accept a line that names no field.
     */
    fun namesTheField(line: String, field: CardField): Boolean =
        field.words.any { line.contains(it) } && CardField.values().filter { it != field }.none { line.contains(it.setting) }

    // ---------------------------------------------------------------------------------------------------------------
    // The files no attachment row names
    // ---------------------------------------------------------------------------------------------------------------

    /** The name of the folder, beside the blobs folder, that `andvari admin restored` moves the files no row names into. */
    const val UNCLAIMED_FOLDER: String = "blobs-unclaimed"

    /**
     * The folder those files go to for the server folder [s]: [UNCLAIMED_FOLDER] in the folder that holds the blobs
     * folder the settings name. It must become the very folder the change moves them to. No code makes it today.
     */
    fun unclaimedFolder(s: BackupFixture.Server): File =
        File(File(HostCli.configFrom(s.env).blobDir).absoluteFile.parentFile, UNCLAIMED_FOLDER)

    /**
     * PLACEHOLDER. Whether what `andvari admin restored` printed ([printed]) says that it moved [n] files into the
     * unclaimed folder: a line that names the folder and the number. It must become the test of the change's own line.
     * No line says it today.
     */
    fun saysMoved(printed: String, n: Int): Boolean =
        printed.lines().any { it.trim().startsWith("${RestoredStart.UNCLAIMED_LINE} ") && it.trim().endsWith("$UNCLAIMED_FOLDER: $n") }

    /**
     * Run the hourly file sweep once, now: the job that removes the attachment rows and files nothing keeps any more. It
     * must be the very job the server schedules every hour, not a test copy.
     */
    fun sweepFiles(s: Services) {
        s.attachments.sweepOrphans()
    }

    /** The grace a file the sweep may remove keeps (one day). */
    fun graceMs(s: Services): Long = s.attachments.orphanTtlMs
}
