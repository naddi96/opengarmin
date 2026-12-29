package dev.opengarmin.app.data

import dev.opengarmin.app.coach.SportCategory
import dev.opengarmin.app.coach.categoryForSport
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** First recorded GPS fix of an activity. */
data class ActivityStartPoint(
    val activityId: Long,
    val latitude: Double,
    val longitude: Double,
)

data class ComparedActivity(
    val activity: ActivityEntity,
    val insights: ActivityInsights,
)

enum class ComparisonMetric {
    Pace, Speed, AvgHeartRate, MaxHeartRate, Distance, Duration, Ascent,
    Cadence, Power, Calories, ExerciseLoad,
}

data class ComparisonRow(
    val metric: ComparisonMetric,
    val values: List<Double?>,
    /** Value minus the reference value; null when either side is missing. */
    val deltas: List<Double?>,
)

enum class ComparisonWarning { DifferentSports, DifferentDistances }

data class ActivityComparison(
    val rows: List<ComparisonRow>,
    val warning: ComparisonWarning?,
    /** Pace is only judged as better or worse when every distance is similar. */
    val similarDistance: Boolean,
) {
    fun row(metric: ComparisonMetric): ComparisonRow? = rows.firstOrNull { it.metric == metric }
}

data class ComparisonCandidates(
    val similar: List<ActivityEntity>,
    val sameSport: List<ActivityEntity>,
    val otherSports: List<ActivityEntity>,
)

object ActivityComparisons {
    private const val SIMILAR_DISTANCE = 0.10
    private const val SIMILAR_DURATION = 0.15
    private const val VERY_DIFFERENT_DISTANCE = 0.25
    private const val SAME_START_METERS = 200.0
    private const val MAX_SIMILAR = 5

    fun sameSport(first: ActivityEntity, second: ActivityEntity): Boolean {
        val category = categoryForSport(first.sport, first.subSport)
        return category == categoryForSport(second.sport, second.subSport) &&
            // "Other" mixes unrelated sports such as swimming and rowing.
            (category != SportCategory.Other || first.sport == second.sport)
    }

    /** Same sport and a similar distance, or a similar duration for indoor sessions. */
    fun isSimilar(reference: ActivityEntity, other: ActivityEntity): Boolean {
        if (!sameSport(reference, other)) return false
        return if (reference.distanceMeters > 0.0) {
            relativeGap(reference.distanceMeters, other.distanceMeters) <= SIMILAR_DISTANCE
        } else {
            other.distanceMeters <= 0.0 &&
                relativeGap(reference.durationSeconds, other.durationSeconds) <= SIMILAR_DURATION
        }
    }

    fun sameStart(first: ActivityStartPoint?, second: ActivityStartPoint?): Boolean =
        first != null && second != null && metersBetween(first, second) <= SAME_START_METERS

    fun candidates(
        reference: ActivityEntity,
        activities: List<ActivityEntity>,
        startPoints: Map<Long, ActivityStartPoint> = emptyMap(),
    ): ComparisonCandidates {
        val others = activities.filter { it.id != reference.id }.sortedByDescending { it.startTime }
        val start = startPoints[reference.id]
        val similar = others
            .filter { isSimilar(reference, it) }
            // Stable sort: recency still decides within each group.
            .sortedByDescending { sameStart(start, startPoints[it.id]) }
            .take(MAX_SIMILAR)
        val similarIds = similar.map { it.id }.toSet()
        val (same, different) = others.filter { it.id !in similarIds }.partition { sameSport(reference, it) }
        return ComparisonCandidates(similar, same, different)
    }

    fun compare(items: List<ComparedActivity>, referenceIndex: Int): ActivityComparison {
        require(referenceIndex in items.indices)
        val oneSport = items.all { sameSport(items.first().activity, it.activity) }
        val isRide = categoryForSport(items.first().activity.sport, items.first().activity.subSport) ==
            SportCategory.Ride
        val distances = items.map { it.insights.session.distanceMeters }
        val reference = distances[referenceIndex]
        val largestGap = distances.maxOf { relativeGap(reference, it) }

        val rows = ComparisonMetric.entries.mapNotNull { metric ->
            val sportSpecific = when (metric) {
                ComparisonMetric.Pace, ComparisonMetric.Speed, ComparisonMetric.Distance,
                ComparisonMetric.Ascent, ComparisonMetric.Cadence, ComparisonMetric.Power,
                -> true
                else -> false
            }
            if (sportSpecific && !oneSport) return@mapNotNull null
            if (metric == ComparisonMetric.Pace && isRide) return@mapNotNull null
            if (metric == ComparisonMetric.Speed && !isRide) return@mapNotNull null
            val values = items.map { valueOf(metric, it.insights.session) }
            if (values.all { it == null }) return@mapNotNull null
            val base = values[referenceIndex]
            ComparisonRow(
                metric = metric,
                values = values,
                deltas = values.map { value -> if (value == null || base == null) null else value - base },
            )
        }
        return ActivityComparison(
            rows = rows,
            warning = when {
                !oneSport -> ComparisonWarning.DifferentSports
                largestGap > VERY_DIFFERENT_DISTANCE -> ComparisonWarning.DifferentDistances
                else -> null
            },
            similarDistance = oneSport && reference > 0.0 && largestGap <= SIMILAR_DISTANCE,
        )
    }

    /** Short date labels that stay distinguishable within one comparison. */
    fun labels(activities: List<ActivityEntity>, locale: Locale = Locale.getDefault()): List<String> {
        fun format(pattern: String) = activities.map {
            SimpleDateFormat(pattern, locale).format(Date(it.startTime * 1000))
        }
        val years = activities.map { activity ->
            Calendar.getInstance().apply { timeInMillis = activity.startTime * 1000 }.get(Calendar.YEAR)
        }
        val short = format(if (years.distinct().size > 1) "d MMM yy" else "d MMM")
        val withTime = format(if (years.distinct().size > 1) "d MMM yy, HH:mm" else "d MMM, HH:mm")
        return short.mapIndexed { index, label ->
            if (short.count { it == label } > 1) withTime[index] else label
        }
    }

    private fun valueOf(metric: ComparisonMetric, session: ActivitySessionMetrics): Double? = when (metric) {
        ComparisonMetric.Pace -> session.avgPaceSecondsPerKm
        ComparisonMetric.Speed -> session.avgSpeedKmh
        ComparisonMetric.AvgHeartRate -> session.avgHeartRate?.toDouble()
        ComparisonMetric.MaxHeartRate -> session.maxHeartRate?.toDouble()
        ComparisonMetric.Distance -> session.distanceMeters.takeIf { it > 0.0 }
        ComparisonMetric.Duration -> session.timerSeconds.takeIf { it > 0.0 }
        ComparisonMetric.Ascent -> session.ascentMeters
        ComparisonMetric.Cadence -> session.avgCadenceSpm
        ComparisonMetric.Power -> session.avgPowerW
        ComparisonMetric.Calories -> session.totalCalories?.toDouble()
        ComparisonMetric.ExerciseLoad -> session.exerciseLoad
    }?.takeIf { it.isFinite() }

    private fun relativeGap(reference: Double, other: Double): Double = when {
        reference == other -> 0.0
        reference <= 0.0 || other <= 0.0 -> 1.0
        else -> abs(other - reference) / reference
    }

    private fun metersBetween(first: ActivityStartPoint, second: ActivityStartPoint): Double {
        val lat1 = Math.toRadians(first.latitude)
        val lat2 = Math.toRadians(second.latitude)
        val dLon = Math.toRadians(second.longitude - first.longitude)
        val a = sin((lat2 - lat1) / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}
