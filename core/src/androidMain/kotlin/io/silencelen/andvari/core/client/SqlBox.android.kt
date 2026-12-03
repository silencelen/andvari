package io.silencelen.andvari.core.client

import android.database.CursorWindow
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Android framework actual — needs no Context (openDatabase by absolute path)
 * and no dependency. WAL via the open's flag (execSQL of a row-returning
 * PRAGMA throws on Android); rawQuery binds are String[]-only, so numeric args are
 * stringified — acceptable per the SqlBox contract (TEXT-column WHEREs only).
 */
private class AndroidSqlBox(path: String) : SqlBox {
    private val db: SQLiteDatabase

    init {
        val file = File(path)
        file.parentFile?.mkdirs()
        // A file is made only where none is there. A damaged file is never deleted: the platform's default answer to
        // one is to delete it and its journal files and open a fresh empty database, which would lose the changes not
        // yet sent and the mark of a stop. KEEP_DAMAGED_FILE does nothing, so the opening or the query throws and the
        // caller reads the file as one that cannot be read. The connection opens in write-ahead logging at once, so an
        // opening never switches the journal mode back and forth and rewrites the header of a file it then cannot read.
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING or
            (if (file.exists()) 0 else SQLiteDatabase.CREATE_IF_NECESSARY)
        db = SQLiteDatabase.openDatabase(path, null, flags, KEEP_DAMAGED_FILE)
        try {
            db.enableWriteAheadLogging()
            db.execSQL("PRAGMA foreign_keys=ON")
        } catch (e: Throwable) {
            db.close()
            throw e
        }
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

/** The answer to a damaged database that does nothing: the file and its journal files stay where they are. */
internal val KEEP_DAMAGED_FILE = DatabaseErrorHandler { }

actual fun openSqlBox(path: String): SqlBox = AndroidSqlBox(path)
