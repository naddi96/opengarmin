package dev.opengarmin.app.data

import dev.opengarmin.app.coach.ComparisonCoachContext
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityComparisonTest {

    @Test
    fun `deltas are relative to the chosen reference`() {
        val items = listOf(run(1, meters = 10_000.0, seconds = 3_000.0, hr = 150), run(2, 10_000.0, 3_100.0, 148))
            .map(::compared)

        val first = ActivityComparisons.compare(items, referenceIndex = 0)
        assertEquals(10.0, first.row(ComparisonMetric.Pace)!!.deltas[1]!!, 1e-6)
        assertEquals(-2.0, first.row(ComparisonMetric.AvgHeartRate)!!.deltas[1]!!, 1e-6)
        assertEquals(0.0, first.row(ComparisonMetric.Pace)!!.deltas[0]!!, 1e-6)

        val second = ActivityComparisons.compare(items, referenceIndex = 1)
        assertEquals(-10.0, second.row(ComparisonMetric.Pace)!!.deltas[0]!!, 1e-6)
    }

    @Test
    fun `missing values have no delta and fully missing rows are hidden`() {
        val items = listOf(run(1, hr = null), run(2, hr = 148)).map(::compared)
        val comparison = ActivityComparisons.compare(items, 0)

        assertNull(comparison.row(ComparisonMetric.AvgHeartRate)!!.values[0])
        assertNull(comparison.row(ComparisonMetric.AvgHeartRate)!!.deltas[1])
        assertNull(comparison.row(ComparisonMetric.Power))
    }

    @Test
    fun `different sports keep only shared metrics`() {
        val items = listOf(run(1), run(2).copy(sport = 2)).map(::compared)
        val comparison = ActivityComparisons.compare(items, 0)

        assertEquals(ComparisonWarning.DifferentSports, comparison.warning)
        assertNull(comparison.row(ComparisonMetric.Pace))
        assertNull(comparison.row(ComparisonMetric.Speed))
        assertNull(comparison.row(ComparisonMetric.Distance))
        assertTrue(comparison.row(ComparisonMetric.Duration) != null)
        assertFalse(comparison.similarDistance)
    }

    @Test
    fun `rides compare speed instead of pace`() {
        val comparison = ActivityComparisons.compare(
            listOf(run(1).copy(sport = 2), run(2).copy(sport = 2)).map(::compared),
            0,
        )
        assertNull(comparison.row(ComparisonMetric.Pace))
        assertTrue(comparison.row(ComparisonMetric.Speed) != null)
    }

    @Test
    fun `very different distances raise a warning`() {
        fun compare(meters: Double) =
            ActivityComparisons.compare(listOf(run(1, 10_000.0), run(2, meters)).map(::compared), 0)

        assertNull(compare(10_500.0).warning)
        assertTrue(compare(10_500.0).similarDistance)
        assertNull(compare(12_000.0).warning)
        assertFalse(compare(12_000.0).similarDistance)
        assertEquals(ComparisonWarning.DifferentDistances, compare(5_000.0).warning)
    }

    @Test
    fun `candidates put similar workouts with the same start first`() {
        val reference = run(1, 10_000.0)
        val recent = run(2, 10_200.0, start = 5_000)
        val sameStart = run(3, 9_800.0, start = 4_000)
        val longRun = run(4, 21_000.0, start = 6_000)
        val ride = run(5, 10_000.0).copy(sport = 2)
        val points = mapOf(
            1L to ActivityStartPoint(1, 45.0, 9.0),
            2L to ActivityStartPoint(2, 46.0, 9.0),
            3L to ActivityStartPoint(3, 45.0005, 9.0),
        )
        val all = listOf(reference, recent, sameStart, longRun, ride)

        val result = ActivityComparisons.candidates(reference, all, points)
        assertEquals(listOf(3L, 2L), result.similar.map { it.id })
        assertEquals(listOf(4L), result.sameSport.map { it.id })
        assertEquals(listOf(5L), result.otherSports.map { it.id })
        assertEquals(listOf(2L, 3L), ActivityComparisons.candidates(reference, all).similar.map { it.id })
    }

    @Test
    fun `indoor sessions are matched by duration`() {
        val reference = run(1, meters = 0.0, seconds = 3_600.0).copy(sport = 10, subSport = 26)
        assertTrue(ActivityComparisons.isSimilar(reference, reference.copy(id = 2, durationSeconds = 3_900.0)))
        assertFalse(ActivityComparisons.isSimilar(reference, reference.copy(id = 3, durationSeconds = 1_800.0)))
    }

    @Test
    fun `labels stay distinct on the same day`() {
        val labels = ActivityComparisons.labels(
            listOf(run(1, start = 1_760_000_000), run(2, start = 1_760_003_600)),
            Locale.ENGLISH,
        )
        assertNotEquals(labels[0], labels[1])
    }

    @Test
    fun `coach context names both ids and marks the reference`() {
        val items = listOf(run(7, 10_000.0, 3_000.0), run(9, 5_000.0, 1_400.0)).map(::compared)
        val text = ComparisonCoachContext.build(items, ActivityComparisons.compare(items, 1), 1, ZoneOffset.UTC)

        assertTrue(text.contains("activity id 7: Running, 1970-01-01 00:16"))
        assertTrue(text.contains("activity id 9 (reference)"))
        assertTrue(text.contains("avg pace 5:00 min/km"))
        assertTrue(text.contains("distance 10.00 km"))
        assertTrue(text.contains("distances are very different"))
    }

    private fun compared(activity: ActivityEntity) =
        ComparedActivity(activity, ActivityAnalysis.build(activity, emptyList(), emptyList(), emptyList()))

    private fun run(
        id: Long,
        meters: Double = 10_000.0,
        seconds: Double = 3_000.0,
        hr: Int? = 150,
        start: Long = 1_000,
    ) = ActivityEntity(
        id = id,
        sourceKey = "test-$id",
        fileName = "test-$id.fit",
        startTime = start,
        sport = 1,
        subSport = 0,
        distanceMeters = meters,
        durationSeconds = seconds,
        elapsedSeconds = seconds,
        avgHeartRate = hr,
        maxHeartRate = null,
        calories = 500,
        ascentMeters = 20,
        descentMeters = 20,
        importedAt = 2_000,
    )
}
