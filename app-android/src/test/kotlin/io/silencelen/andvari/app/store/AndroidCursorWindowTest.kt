package io.silencelen.andvari.app.store

import android.database.sqlite.SQLiteDatabase
import io.silencelen.andvari.core.client.openSqlBox
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Android's own SQLite and cursor window, as Robolectric runs them on the computer: before any test of the app's store
 * leans on them, this shows that they refuse what a phone refuses. A phone reads every row through a cursor window of
 * 2 MB by default (the platform's `config_cursorWindowSize`), and a row larger than the window cannot be read at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
// Robolectric would otherwise put Conscrypt first among the JVM's security providers, for every later test in the same
// JVM: the TLS tests of the bell socket then shake hands through Conscrypt instead of the JVM's own TLS, and fail.
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidCursorWindowTest {

    @Test
    fun aThreeMegabyteRowIsRefusedByAndroidsDefaultCursorWindowAsOnAPhone() {
        val db = SQLiteDatabase.openOrCreateDatabase(File(createTempDirectory("andvari-window").toFile(), "window.db"), null)
        db.execSQL("CREATE TABLE t(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        val small = "s".repeat(1024 * 1024)
        val large = "l".repeat(3 * 1024 * 1024)
        db.execSQL("INSERT INTO t(k,v) VALUES(?,?)", arrayOf("small", small))
        db.execSQL("INSERT INTO t(k,v) VALUES(?,?)", arrayOf("large", large))

        // A row of 1 MB reads through the default window: the refusal below is the window's, not a fault of the store.
        val read = db.rawQuery("SELECT v FROM t WHERE k=?", arrayOf("small")).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        assertEquals(small.length, read?.length, "a row of 1 MB reads through the default window")

        val refused = runCatching {
            db.rawQuery("SELECT v FROM t WHERE k=?", arrayOf("large")).use { c -> if (c.moveToFirst()) c.getString(0).length else -1 }
        }
        val e = refused.exceptionOrNull() ?: fail("a row of ${large.length} bytes was read through the default window (${refused.getOrNull()} characters); a phone refuses it")
        println("A row of ${large.length} bytes through the default window: ${e::class.qualifiedName}: ${e.message}")
        assertTrue(
            e.message.orEmpty().contains("Row too big to fit into CursorWindow"),
            "the refusal is the platform's own: ${e::class.qualifiedName}: ${e.message}",
        )
        db.close()
    }

    /**
     * The app's own box reads the largest row its store writes: a mark that holds two copies of an item at the server's
     * limit (2 MiB of envelope text each) with their fields.
     */
    @Test
    fun theAppsBoxReadsARowOfTwoCopiesOfAnItemAtTheServersLimit() {
        val box = openSqlBox(File(createTempDirectory("andvari-window").toFile(), "box.db").absolutePath)
        box.exec("CREATE TABLE t(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        val copy = "b".repeat(2 * 1024 * 1024)
        val row = "{\"kept\":{\"blob\":\"$copy\"},\"served\":{\"blob\":\"$copy\"}," + "\"f\":\"${"x".repeat(4096)}\"}"
        box.exec("INSERT INTO t(k,v) VALUES(?,?)", "mark", row)
        val read = runCatching { box.query("SELECT v FROM t WHERE k=?", "mark") { it.string(0) }.single() }
        assertEquals(row.length, read.getOrNull()?.length, "a row of ${row.length} bytes through the app's box: ${read.exceptionOrNull()?.message}")
        box.close()
    }
}

/** The Android level the store's tests run on under Robolectric: the level the app compiles against. */
const val ROBOLECTRIC_SDK = 35
