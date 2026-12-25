package dev.opengarmin.app.data

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.opengarmin.protocol.Gfdi
import java.time.LocalDate
import java.time.ZoneId

/**
 * Repairs heart-rate samples stored before schema 15.
 *
 * `timestamp_16` holds the low 16 bits of a Garmin-epoch time, but it used to
 * be merged into a Unix reference. Every sample resolved that way landed
 * exactly [SHIFT_SECONDS] (5h 24m 16s) early, and samples from before about
 * 05:24 were filed under the previous day.
 *
 * Only `hr` samples are affected: every other kind carries a full timestamp.
 * The monitoring files write heart rate with `timestamp_16` alone, so all
 * stored `hr` samples are moved, except those that would end up later than
 * the import that stored them, which can only have been correct already.
 */
internal object HeartRateTimestampRepair {
    /** Low 16 bits of the Garmin epoch: the constant error of the old merge. */
    const val SHIFT_SECONDS = Gfdi.GARMIN_EPOCH_UNIX and 0xFFFFL

    /** Tolerated difference between the watch and phone clocks. */
    private const val CLOCK_SLACK_SECONDS = 600L

    private class Day(val id: Long, val date: LocalDate, val updatedAt: Long)

    fun run(db: SupportSQLiteDatabase, zone: ZoneId = ZoneId.systemDefault()) {
        val days = daysWithHeartRate(db)
        val touched = LinkedHashSet<Long>()
        // Newest first, so samples handed to the next day are not moved twice.
        for (day in days) {
            touched += day.id
            db.execSQL(
                "UPDATE wellness_samples SET timestamp = timestamp + ? " +
                    "WHERE dayId = ? AND kind = 'hr' AND timestamp + ? <= ?",
                arrayOf<Any?>(SHIFT_SECONDS, day.id, SHIFT_SECONDS, day.updatedAt + CLOCK_SLACK_SECONDS),
            )
            val nextDate = day.date.plusDays(1)
            val nextStart = nextDate.atStartOfDay(zone).toEpochSecond()
            if (!hasHeartRateFrom(db, day.id, nextStart)) continue
            val nextId = dayId(db, nextDate) ?: insertDay(db, nextDate, day.updatedAt)
            touched += nextId
            db.execSQL(
                "UPDATE wellness_samples SET dayId = ? WHERE dayId = ? AND kind = 'hr' AND timestamp >= ?",
                arrayOf<Any?>(nextId, day.id, nextStart),
            )
        }
        touched.forEach { recompute(db, it) }
        recomputeSleepLowest(db)
        touched.forEach { deleteIfEmpty(db, it) }
    }

    private fun daysWithHeartRate(db: SupportSQLiteDatabase): List<Day> {
        val days = ArrayList<Day>()
        db.query(
            "SELECT id, date, updatedAt FROM wellness_days " +
                "WHERE id IN (SELECT dayId FROM wellness_samples WHERE kind = 'hr') ORDER BY date DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val date = runCatching { LocalDate.parse(cursor.getString(1)) }.getOrNull() ?: continue
                days += Day(cursor.getLong(0), date, cursor.getLong(2))
            }
        }
        return days
    }

    private fun hasHeartRateFrom(db: SupportSQLiteDatabase, dayId: Long, start: Long): Boolean =
        db.query(
            "SELECT 1 FROM wellness_samples WHERE dayId = ? AND kind = 'hr' AND timestamp >= ? LIMIT 1",
            arrayOf<Any?>(dayId, start),
        ).use { it.moveToNext() }

    private fun dayId(db: SupportSQLiteDatabase, date: LocalDate): Long? =
        db.query("SELECT id FROM wellness_days WHERE date = ?", arrayOf<Any?>(date.toString()))
            .use { if (it.moveToNext()) it.getLong(0) else null }

    private fun insertDay(db: SupportSQLiteDatabase, date: LocalDate, updatedAt: Long): Long {
        db.execSQL(
            "INSERT INTO wellness_days (date, steps, distanceMeters, activeCalories, activeSeconds, " +
                "updatedAt, monitoringAt) VALUES (?, 0, 0, 0, 0, ?, 0)",
            arrayOf<Any?>(date.toString(), updatedAt),
        )
        return checkNotNull(dayId(db, date))
    }

    /** Average and maximum heart rate always come from the stored samples. */
    private fun recompute(db: SupportSQLiteDatabase, dayId: Long) {
        db.execSQL(
            "UPDATE wellness_days SET " +
                "avgHeartRate = (SELECT CAST(ROUND(AVG(value)) AS INTEGER) FROM wellness_samples " +
                "WHERE dayId = ? AND kind = 'hr'), " +
                "maxHeartRate = (SELECT CAST(ROUND(MAX(value)) AS INTEGER) FROM wellness_samples " +
                "WHERE dayId = ? AND kind = 'hr') WHERE id = ?",
            arrayOf<Any?>(dayId, dayId, dayId),
        )
    }

    /**
     * The lowest sleeping heart rate was picked from the misplaced samples.
     * Cloud recovery never sets it, so a stored value is always recomputed; it
     * becomes empty when no sample really falls inside the sleep window.
     */
    private fun recomputeSleepLowest(db: SupportSQLiteDatabase) {
        db.execSQL(
            "UPDATE wellness_days SET sleepLowestHeartRate = (" +
                "SELECT CAST(ROUND(MIN(s.value)) AS INTEGER) FROM wellness_samples s " +
                "JOIN wellness_days d ON d.id = s.dayId " +
                "WHERE s.kind = 'hr' " +
                "AND d.date IN (wellness_days.date, date(wellness_days.date, '-1 day')) " +
                "AND s.timestamp BETWEEN wellness_days.sleepStart AND wellness_days.sleepEnd) " +
                "WHERE sleepLowestHeartRate IS NOT NULL " +
                "AND sleepStart IS NOT NULL AND sleepEnd IS NOT NULL",
        )
    }

    /**
     * A first sync could create a day that held nothing but misplaced samples.
     * Such a row is dropped only when no sample, stage or value is left in it.
     */
    private fun deleteIfEmpty(db: SupportSQLiteDatabase, dayId: Long) {
        val hasChildren = db.query(
            "SELECT 1 FROM wellness_samples WHERE dayId = ? UNION ALL " +
                "SELECT 1 FROM sleep_stages WHERE date = (SELECT date FROM wellness_days WHERE id = ?) LIMIT 1",
            arrayOf<Any?>(dayId, dayId),
        ).use { it.moveToNext() }
        if (hasChildren) return
        val empty = db.query("SELECT * FROM wellness_days WHERE id = ?", arrayOf<Any?>(dayId)).use { cursor ->
            cursor.moveToNext() && (0 until cursor.columnCount).all { index ->
                cursor.getColumnName(index) in BOOKKEEPING_COLUMNS ||
                    cursor.isNull(index) ||
                    cursor.getString(index).toDoubleOrNull() == 0.0
            }
        }
        if (empty) db.execSQL("DELETE FROM wellness_days WHERE id = ?", arrayOf<Any?>(dayId))
    }

    private val BOOKKEEPING_COLUMNS = setOf("id", "date", "updatedAt", "monitoringAt")
}
