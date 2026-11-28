package io.silencelen.andvari.hostile

import io.silencelen.andvari.server.Db

/**
 * A process that runs on a put-back database as the server does: it opens the database with the server's own [Db]
 * (which switches it to write-ahead mode), commits `args[1]` rows into the server's settings, says "ready" and waits,
 * never closing the database, until its parent stops or kills it. What it committed then lies in the write-ahead file
 * beside the database, as after a server that was stopped or killed.
 */
object UsedDatabaseChild {
    @JvmStatic fun main(args: Array<String>) {
        val db = Db(args[0])
        val rows = args[1].toInt()
        db.tx { c ->
            c.prepareStatement("INSERT INTO meta(key,value) VALUES(?,?)").use { st ->
                for (i in 1..rows) {
                    st.setString(1, "taken by the server $i")
                    st.setString(2, "row $i")
                    st.executeUpdate()
                }
            }
        }
        println("ready")
        System.out.flush()
        Thread.sleep(600_000)
    }
}
