package `in`.pratik.smartexpenses.di

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class Migration5To6Test {
    @Test fun `migration adds required fields and new tables without dropping legacy rows`() {
        val sql = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL") sql += args!![0] as String
            null
        } as SupportSQLiteDatabase

        MIGRATION_5_6.migrate(db)

        listOf("avl REAL", "holder TEXT", "sources TEXT NOT NULL DEFAULT ''", "status TEXT NOT NULL DEFAULT 'ACTIVE'",
            "outstanding REAL", "heldMatchId TEXT", "arrivedAt TEXT", "recheckCategory INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE IF NOT EXISTS unassigned_alerts", "CREATE TABLE IF NOT EXISTS dismissed_gaps",
            "reviewStatus IN ('EMAIL_DUPLICATE', 'SMS_DUPLICATE', 'MANUAL_DUPLICATE')")
            .forEach { expected -> assertTrue("Missing migration SQL: $expected", sql.any { it.contains(expected) }) }
        assertTrue(sql.none { it.contains("DROP TABLE", ignoreCase = true) || it.contains("DELETE FROM", ignoreCase = true) })
    }
}
