package dev.opengarmin.app.coach

import dev.opengarmin.app.data.ActivityComparison
import dev.opengarmin.app.data.ComparedActivity
import dev.opengarmin.app.data.ComparisonMetric
import dev.opengarmin.app.data.ComparisonWarning
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Hidden context sent with a coach question about a workout comparison.
 *
 * It carries the activity ids, so the model does not have to guess workouts
 * from dates, and the values already on screen, so providers without tool
 * calling can still answer.
 */
object ComparisonCoachContext {
    private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    fun build(
        items: List<ComparedActivity>,
        comparison: ActivityComparison,
        referenceIndex: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        appendLine("[App context: the user is asking about these workouts, selected in the comparison screen]")
        items.forEachIndexed { index, item ->
            val activity = item.activity
            append("- activity id ${activity.id}")
            if (index == referenceIndex) append(" (reference)")
            append(": ${sportLabel(activity.sport)}, ")
            append(DATE_TIME.format(Instant.ofEpochSecond(activity.startTime).atZone(zone)))
            comparison.rows.forEach { row ->
                row.values[index]?.let { append("; ${label(row.metric)} ${value(row.metric, it)}") }
            }
            appendLine()
        }
        when (comparison.warning) {
            ComparisonWarning.DifferentSports ->
                appendLine("The sports differ: compare only effort, duration and load, never pace or speed.")
            ComparisonWarning.DifferentDistances ->
                appendLine("The distances are very different: take that into account before judging pace.")
            null -> Unit
        }
        append(
            "If tools are available, call get_activity for these exact ids in the same turn to read laps, zones and " +
                "running dynamics; do not search with list_activities. Refer to workouts by date, never by id. " +
                "A higher heart rate is not worse by itself. Point out missing data and conditions that make " +
                "the comparison less fair, such as climb or temperature.",
        )
    }

    private fun label(metric: ComparisonMetric): String = when (metric) {
        ComparisonMetric.Pace -> "avg pace"
        ComparisonMetric.Speed -> "avg speed"
        ComparisonMetric.AvgHeartRate -> "avg HR"
        ComparisonMetric.MaxHeartRate -> "max HR"
        ComparisonMetric.Distance -> "distance"
        ComparisonMetric.Duration -> "duration"
        ComparisonMetric.Ascent -> "ascent"
        ComparisonMetric.Cadence -> "avg cadence"
        ComparisonMetric.Power -> "avg power"
        ComparisonMetric.Calories -> "calories"
        ComparisonMetric.ExerciseLoad -> "exercise load"
    }

    private fun value(metric: ComparisonMetric, value: Double): String {
        fun number(pattern: String, amount: Double = value) = String.format(Locale.US, pattern, amount)
        return when (metric) {
            ComparisonMetric.Pace -> clock(value) + " min/km"
            ComparisonMetric.Speed -> number("%.1f km/h")
            ComparisonMetric.AvgHeartRate, ComparisonMetric.MaxHeartRate -> number("%.0f bpm")
            ComparisonMetric.Distance -> number("%.2f km", value / 1000.0)
            ComparisonMetric.Duration -> clock(value) + " (h:mm:ss or m:ss)"
            ComparisonMetric.Ascent -> number("%.0f m")
            ComparisonMetric.Cadence -> number("%.0f per min")
            ComparisonMetric.Power -> number("%.0f W")
            ComparisonMetric.Calories -> number("%.0f kcal")
            ComparisonMetric.ExerciseLoad -> number("%.0f")
        }
    }

    private fun clock(seconds: Double): String {
        val total = Math.round(seconds)
        val hours = total / 3600
        val minutes = total % 3600 / 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, total % 60)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, total % 60)
        }
    }
}
