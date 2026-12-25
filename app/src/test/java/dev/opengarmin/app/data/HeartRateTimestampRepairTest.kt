package dev.opengarmin.app.data

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.time.LocalDateTime
import java.time.ZoneId

/** Runs the 14 to 15 data repair against a real SQLite database. */
class HeartRateTimestampRepairTest {
    private val zone = ZoneId.of("Europe/Rome")
    private val shift = 5 * 3600L + 24 * 60 + 16
    private lateinit var connection: Connection

    @Before
    fun setUp() {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        exec(
            "CREATE TABLE wellness_days (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL UNIQUE, " +
                "steps INTEGER NOT NULL, distanceMeters REAL NOT NULL, activeCalories INTEGER NOT NULL, " +
                "activeSeconds INTEGER NOT NULL, avgHeartRate INTEGER, maxHeartRate INTEGER, " +
                "updatedAt INTEGER NOT NULL, monitoringAt INTEGER NOT NULL, sleepStart INTEGER, sleepEnd INTEGER, " +
                "sleepLowestHeartRate INTEGER)",
        )
        exec(
            "CREATE TABLE wellness_samples (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, dayId INTEGER NOT NULL, " +
                "timestamp INTEGER NOT NULL, kind TEXT NOT NULL, value REAL NOT NULL)",
        )
        exec("CREATE TABLE sleep_stages (id INTEGER PRIMARY KEY, date TEXT NOT NULL)")
    }

    @After
    fun tearDown() = connection.close()

    @Test
    fun `shift is the low half of the garmin epoch`() {
        assertEquals(shift, HeartRateTimestampRepair.SHIFT_SECONDS)
    }

    @Test
    fun `moves samples to their real time and day exactly once`() {
        val noon = at(19, 12, 0)
        day(1, "2026-10-17", steps = 5000, updatedAt = noon)
        day(2, "2026-10-18", steps = 6000, updatedAt = noon)
        day(3, "2026-10-19", steps = 900, updatedAt = noon)
        wrongHr(1, at(17, 20, 0), 80)
        wrongHr(1, at(18, 3, 0), 50) // was filed under the 17th
        wrongHr(2, at(18, 9, 0), 90)
        wrongHr(2, at(19, 0, 0), 60) // exactly midnight
        sample(2, at(18, 9, 0), "stress", 30)

        repair()

        assertEquals(listOf(1L to at(17, 20, 0), 2L to at(18, 3, 0), 2L to at(18, 9, 0), 3L to at(19, 0, 0)), hr())
        assertEquals(at(18, 9, 0), long("SELECT timestamp FROM wellness_samples WHERE kind = 'stress'"))
        assertEquals(70L, long("SELECT avgHeartRate FROM wellness_days WHERE id = 2"))
        assertEquals(90L, long("SELECT maxHeartRate FROM wellness_days WHERE id = 2"))
        assertEquals(60L, long("SELECT avgHeartRate FROM wellness_days WHERE id = 3"))
        assertEquals(6000L, long("SELECT steps FROM wellness_days WHERE id = 2"))
    }

    @Test
    fun `leaves samples that would land after their import`() {
        val imported = at(18, 12, 0)
        day(1, "2026-10-18", steps = 100, updatedAt = imported)
        sample(1, at(18, 11, 50), "hr", 75)
        wrongHr(1, at(18, 11, 55), 77)

        repair()

        assertEquals(listOf(1L to at(18, 11, 50), 1L to at(18, 11, 55)), hr())
    }

    @Test
    fun `creates a missing day and drops one that held only misplaced samples`() {
        day(1, "2026-10-17", steps = 0, updatedAt = at(18, 12, 0))
        wrongHr(1, at(18, 2, 0), 55)

        repair()

        assertEquals(1L, long("SELECT COUNT(*) FROM wellness_days"))
        assertEquals(1L, long("SELECT COUNT(*) FROM wellness_days d JOIN wellness_samples s ON s.dayId = d.id WHERE d.date = '2026-10-18' AND d.avgHeartRate = 55"))
    }

    @Test
    fun `recomputes the lowest sleeping heart rate across midnight`() {
        day(1, "2026-10-17", steps = 1, updatedAt = at(18, 12, 0))
        day(2, "2026-10-18", steps = 1, updatedAt = at(18, 12, 0))
        exec("UPDATE wellness_days SET sleepStart = ${at(17, 23, 0)}, sleepEnd = ${at(18, 7, 0)}, sleepLowestHeartRate = 66 WHERE id = 2")
        wrongHr(1, at(17, 23, 30), 48)
        wrongHr(1, at(18, 4, 0), 51)
        wrongHr(2, at(18, 10, 0), 45)

        repair()

        assertEquals(48L, long("SELECT sleepLowestHeartRate FROM wellness_days WHERE id = 2"))
        assertNull(long("SELECT sleepLowestHeartRate FROM wellness_days WHERE id = 1"))
    }

    @Test
    fun `does nothing on an empty database`() = repair()

    private fun repair() = HeartRateTimestampRepair.run(database(), zone)

    private fun at(day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(2026, 10, day, hour, minute).atZone(zone).toEpochSecond()

    private fun day(id: Long, date: String, steps: Int, updatedAt: Long) = exec(
        "INSERT INTO wellness_days (id, date, steps, distanceMeters, activeCalories, activeSeconds, updatedAt, " +
            "monitoringAt) VALUES ($id, '$date', $steps, 0, 0, 0, $updatedAt, 5)",
    )

    private fun wrongHr(dayId: Long, trueTime: Long, bpm: Int) = sample(dayId, trueTime - shift, "hr", bpm)

    private fun sample(dayId: Long, time: Long, kind: String, value: Int) =
        exec("INSERT INTO wellness_samples (dayId, timestamp, kind, value) VALUES ($dayId, $time, '$kind', $value)")

    private fun hr(): List<Pair<Long, Long>> = connection.createStatement().use { statement ->
        val rows = statement.executeQuery("SELECT dayId, timestamp FROM wellness_samples WHERE kind = 'hr' ORDER BY timestamp")
        buildList { while (rows.next()) add(rows.getLong(1) to rows.getLong(2)) }
    }

    private fun long(sql: String): Long? = connection.createStatement().use { statement ->
        val rows = statement.executeQuery(sql)
        rows.next()
        rows.getLong(1).takeUnless { rows.wasNull() }
    }

    private fun exec(sql: String) {
        connection.createStatement().use { it.execute(sql) }
    }

    /** The few SupportSQLiteDatabase calls the repair uses, backed by JDBC. */
    private fun database(): SupportSQLiteDatabase = proxy { name, args ->
        val sql = args[0] as String
        val bind = (args.getOrNull(1) as? Array<*>).orEmpty()
        val statement = connection.prepareStatement(sql)
        bind.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        when (name) {
            "execSQL" -> statement.use { it.executeUpdate(); null }
            "query" -> {
                val rows = statement.executeQuery()
                proxy<Cursor> { call, cursorArgs ->
                    val column = (cursorArgs.getOrNull(0) as? Int)?.plus(1) ?: 0
                    when (call) {
                        "moveToNext" -> rows.next()
                        "getLong" -> rows.getLong(column)
                        "getString" -> rows.getString(column)
                        "isNull" -> rows.getObject(column) == null
                        "getColumnCount" -> rows.metaData.columnCount
                        "getColumnName" -> rows.metaData.getColumnName(column)
                        "close" -> { statement.close(); null }
                        else -> error("Unexpected cursor call $call")
                    }
                }
            }
            else -> error("Unexpected database call $name")
        }
    }

    private inline fun <reified T> proxy(crossinline handler: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            handler(method.name, args ?: emptyArray<Any?>())
        } as T
}
