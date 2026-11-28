package io.silencelen.andvari.core.client

import android.database.CursorWindow
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Android framework actual — needs no Context (openOrCreateDatabase by absolute path)
 * and no dependency. WAL via enableWriteAheadLogging (execSQL of a row-returning
 * PRAGMA throws on Android); rawQuery binds are String[]-only, so numeric args are
 * stringified — acceptable per the SqlBox contract (TEXT-column WHEREs only).
 */
private class AndroidSqlBox(path: String) : SqlBox {
    private val db: SQLiteDatabase

    init {
        File(path).parentFile?.mkdirs()
        db = SQLiteDatabase.openOrCreateDatabase(File(path), null)
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA foreign_keys=ON")
    }

    override fun exec(sql: String, vararg args: Any?) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args)
    }

    override fun <T> query(sql: String, vararg args: Any?, map: (SqlRow) -> T): List<T> {
        val bind = args.map { it?.toString() }.toTypedArray()
        db.rawQuery(sql, bind).use { c ->
            // The platform's default window (2 MB) cannot hold one row of an item at the server's limit; a row larger
            // than the window cannot be read at all. Set before the first row is read, so the first fill uses it.
            (c as? SQLiteCursor)?.setWindow(CursorWindow(null, WINDOW_BYTES))
            val row = object : SqlRow {
                override fun string(i: Int): String? = if (c.isNull(i)) null else c.getString(i)
                override fun long(i: Int): Long = c.getLong(i)
                override fun int(i: Int): Int = c.getInt(i)
            }
            return buildList { while (c.moveToNext()) add(map(row)) }
        }
    }

    override fun tx(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override var userVersion: Int
        get() = db.version
        set(value) { db.version = value }

    override fun close() = db.close()
}

/**
 * The cursor window every query reads through, in bytes. No row the store writes holds more than one copy of an item:
 * an item's own row, a held item, a waiting put, the trash's kept envelope and a quarantined row each hold one envelope
 * with its fields. At the server's default limit for one item (2 MiB of envelope text) such a row is about 2.1 MB,
 * more than the platform's default window of 2 MB; 8 MiB holds it with room to spare. An operator may raise the
 * server's limit up to 8 MiB, and a row of an item at or near that limit is larger than this window too. The platform
 * fills the window only as far as the rows need it.
 */
internal const val WINDOW_BYTES = 8L * 1024 * 1024

actual fun openSqlBox(path: String): SqlBox = AndroidSqlBox(path)
