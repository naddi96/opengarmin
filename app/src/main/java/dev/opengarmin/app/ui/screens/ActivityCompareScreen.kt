package dev.opengarmin.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.opengarmin.app.coach.ChartPoint
import dev.opengarmin.app.coach.ComparisonCoachContext
import dev.opengarmin.app.coach.SportCategory
import dev.opengarmin.app.coach.categoryForSport
import dev.opengarmin.app.data.ActivityComparison
import dev.opengarmin.app.data.ActivityComparisons
import dev.opengarmin.app.data.ActivityEntity
import dev.opengarmin.app.data.ActivityInsights
import dev.opengarmin.app.data.ActivitySample
import dev.opengarmin.app.data.ActivityStartPoint
import dev.opengarmin.app.data.ComparedActivity
import dev.opengarmin.app.data.ComparisonMetric
import dev.opengarmin.app.data.ComparisonRow
import dev.opengarmin.app.data.ComparisonWarning
import dev.opengarmin.app.data.HeartRateZoneSample
import dev.opengarmin.app.data.HeartRateZones
import dev.opengarmin.app.i18n.Text
import dev.opengarmin.app.i18n.tr
import dev.opengarmin.app.ui.components.CompactCard
import dev.opengarmin.app.ui.components.DividerLine
import dev.opengarmin.app.ui.components.EmptyState
import dev.opengarmin.app.ui.components.ErrorState
import dev.opengarmin.app.ui.components.IconButtonRound
import dev.opengarmin.app.ui.components.InteractiveChart
import dev.opengarmin.app.ui.components.InteractiveSeries
import dev.opengarmin.app.ui.components.LoadingState
import dev.opengarmin.app.ui.components.PillChip
import dev.opengarmin.app.ui.components.PrimaryButton
import dev.opengarmin.app.ui.components.PulseCard
import dev.opengarmin.app.ui.components.SegmentedControl
import dev.opengarmin.app.ui.components.SuggestionChip
import dev.opengarmin.app.ui.components.ZoneBar
import dev.opengarmin.app.ui.components.ZoneLegend
import dev.opengarmin.app.ui.theme.PulseColors
import dev.opengarmin.app.ui.theme.PulseSpacing
import dev.opengarmin.app.util.formatDate
import dev.opengarmin.app.util.formatDistanceKm
import dev.opengarmin.app.util.formatElapsedTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/** One fixed colour per compared workout, kept when the reference changes. */
private val ComparisonColors = listOf(PulseColors.Accent, PulseColors.Blue)

private sealed interface CompareLoad {
    data object Loading : CompareLoad
    data object Failed : CompareLoad
    data class Ready(val items: List<ComparedActivity>) : CompareLoad
}

@Composable
fun ActivityCompareScreen(
    first: ActivityEntity,
    second: ActivityEntity,
    activities: List<ActivityEntity>,
    maxHeartRate: Int?,
    loadInsights: suspend (Long) -> ActivityInsights?,
    loadStartPoints: suspend (List<Long>) -> Map<Long, ActivityStartPoint>,
    coachConfigured: Boolean,
    coachBusy: Boolean,
    /** Question shown in the chat, and hidden context for the model. */
    onAskCoach: (String, String) -> Unit,
    onSetUpCoach: () -> Unit,
    onChangeSecond: (ActivityEntity) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var referenceIndex by rememberSaveable(first.id, second.id) { mutableIntStateOf(0) }
    var section by rememberSaveable { mutableIntStateOf(0) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var load by remember(first.id, second.id) { mutableStateOf<CompareLoad>(CompareLoad.Loading) }
    LaunchedEffect(first.id, second.id, attempt) {
        load = CompareLoad.Loading
        load = try {
            val items = listOf(first, second).map { activity ->
                loadInsights(activity.id)?.let { ComparedActivity(activity, it) }
            }
            if (items.any { it == null }) CompareLoad.Failed else CompareLoad.Ready(items.filterNotNull())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CompareLoad.Failed
        }
    }
    val pair = listOf(first, second)
    val labels = ActivityComparisons.labels(pair)

    if (pickerOpen) {
        ComparePickerSheet(
            reference = first,
            activities = activities,
            loadStartPoints = loadStartPoints,
            onPick = {
                pickerOpen = false
                onChangeSecond(it)
            },
            onDismiss = { pickerOpen = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = PulseSpacing.lg, end = PulseSpacing.lg, top = PulseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(PulseSpacing.md),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md),
        ) {
            IconButtonRound(
                icon = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
            )
            Text(
                "Compare",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                color = PulseColors.Text,
            )
            PrimaryButton("Change", { pickerOpen = true })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md)) {
            pair.forEachIndexed { index, activity ->
                WorkoutChip(
                    title = activityTitle(activity),
                    label = labels[index],
                    color = ComparisonColors[index],
                    isReference = index == referenceIndex,
                    onClick = { referenceIndex = index },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        SegmentedControl(
            options = listOf("Summary", "Charts"),
            selectedIndex = section,
            onSelected = { section = it },
        )
        when (val state = load) {
            CompareLoad.Loading -> LoadingState()
            CompareLoad.Failed -> ErrorState(
                message = "The data of these workouts could not be read.",
                onRetry = { attempt++ },
            )
            is CompareLoad.Ready -> key(section) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(PulseSpacing.lg),
                ) {
                    if (section == 0) {
                        val comparison = remember(state, referenceIndex) {
                            ActivityComparisons.compare(state.items, referenceIndex)
                        }
                        CompareHeadline(comparison, labels, referenceIndex)
                        AskCoachCard(
                            names = pair.mapIndexed { index, activity ->
                                "${tr(activityTitle(activity))} ${labels[index]}"
                            },
                            referenceIndex = referenceIndex,
                            configured = coachConfigured,
                            busy = coachBusy,
                            onAsk = { question ->
                                onAskCoach(
                                    question,
                                    ComparisonCoachContext.build(state.items, comparison, referenceIndex),
                                )
                            },
                            onSetUp = onSetUpCoach,
                        )
                        CompareTable(state.items, comparison, labels, referenceIndex)
                        CompareZones(state.items, labels, maxHeartRate)
                    } else {
                        CompareCharts(state.items, labels)
                    }
                    Spacer(Modifier.height(PulseSpacing.xl))
                }
            }
        }
    }
}

@Composable
private fun WorkoutChip(
    title: String,
    label: String,
    color: Color,
    isReference: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .heightIn(min = PulseSpacing.touchTarget)
            .clip(MaterialTheme.shapes.medium)
            .background(PulseColors.Surface)
            .border(1.dp, if (isReference) color else PulseColors.Border, MaterialTheme.shapes.medium)
            .selectable(selected = isReference, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = PulseSpacing.lg, vertical = PulseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Column {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = PulseColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (isReference) tr("%s · reference", tr(title)) else tr(title),
                style = MaterialTheme.typography.labelSmall,
                color = PulseColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Summary
// ---------------------------------------------------------------------------

@Composable
private fun CompareHeadline(
    comparison: ActivityComparison,
    labels: List<String>,
    referenceIndex: Int,
) {
    val otherIndex = 1 - referenceIndex
    PulseCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PulseSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(PulseSpacing.sm),
        ) {
            Text("In short", style = MaterialTheme.typography.labelMedium, color = PulseColors.TextMuted)
            Text(
                headline(comparison, labels[referenceIndex], labels[otherIndex], otherIndex),
                style = MaterialTheme.typography.titleMedium,
                color = PulseColors.Text,
            )
            heartRateSentence(comparison, otherIndex)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = PulseColors.TextMuted)
            }
            when (comparison.warning) {
                ComparisonWarning.DifferentSports ->
                    "Different sports: only the metrics they share are shown."
                ComparisonWarning.DifferentDistances ->
                    "Very different distances: a shorter workout is usually faster."
                null -> null
            }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = PulseColors.Orange)
            }
        }
    }
}

/** Ready-made questions: one tap opens a new coach chat about these two workouts. */
@Composable
private fun AskCoachCard(
    names: List<String>,
    referenceIndex: Int,
    configured: Boolean,
    busy: Boolean,
    onAsk: (String) -> Unit,
    onSetUp: () -> Unit,
) {
    PulseCard(elevated = true, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PulseSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(PulseSpacing.md),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md),
            ) {
                Icon(
                    Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = PulseColors.Accent,
                    modifier = Modifier.size(18.dp),
                )
                Text("Ask Coach", style = MaterialTheme.typography.titleSmall, color = PulseColors.Text)
            }
            when {
                !configured -> {
                    Text(
                        "Add an AI provider to ask the coach about these workouts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PulseColors.TextMuted,
                    )
                    PrimaryButton("Provider settings", onSetUp)
                }
                busy -> Text(
                    "The coach is still answering another question.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PulseColors.TextMuted,
                )
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md),
                    ) {
                        listOf(
                            tr("Which one went better, and why?"),
                            tr("What changed between the two?"),
                            tr("What should I work on next?"),
                        ).forEach { question ->
                            val message = tr(
                                "Comparing %1\$s with %2\$s. %3\$s",
                                names[referenceIndex],
                                names[1 - referenceIndex],
                                question,
                            )
                            SuggestionChip(label = question, onClick = { onAsk(message) })
                        }
                    }
                    Text(
                        "Sends the data of these workouts to your AI provider.",
                        style = MaterialTheme.typography.labelSmall,
                        color = PulseColors.TextMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompareTable(
    items: List<ComparedActivity>,
    comparison: ActivityComparison,
    labels: List<String>,
    referenceIndex: Int,
) {
    PulseCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = PulseSpacing.xl, vertical = PulseSpacing.lg)) {
            Row(modifier = Modifier.padding(bottom = PulseSpacing.md)) {
                Spacer(Modifier.weight(1f))
                labels.forEachIndexed { index, label ->
                    Text(
                        label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = ComparisonColors[index],
                        textAlign = TextAlign.End,
                    )
                }
            }
            comparison.rows.forEach { row ->
                DividerLine()
                MetricRow(row, items, referenceIndex, comparison.similarDistance)
            }
        }
    }
}

@Composable
private fun headline(
    comparison: ActivityComparison,
    reference: String,
    other: String,
    otherIndex: Int,
): String {
    // Deltas are "other minus reference"; the sentence describes the reference.
    comparison.row(ComparisonMetric.Pace)?.deltas?.get(otherIndex)?.let { delta ->
        val seconds = delta.roundToInt()
        return when {
            abs(seconds) <= 2 -> tr("%1\$s and %2\$s had a similar pace", reference, other)
            seconds > 0 -> tr("%1\$s: %2\$s per km faster than %3\$s", reference, secondsLabel(seconds), other)
            else -> tr("%1\$s: %2\$s per km slower than %3\$s", reference, secondsLabel(-seconds), other)
        }
    }
    comparison.row(ComparisonMetric.Speed)?.deltas?.get(otherIndex)?.let { delta ->
        val speed = "%.1f km/h".format(abs(delta))
        return when {
            abs(delta) < 0.2 -> tr("%1\$s and %2\$s had a similar speed", reference, other)
            delta < 0 -> tr("%1\$s: %2\$s faster than %3\$s", reference, speed, other)
            else -> tr("%1\$s: %2\$s slower than %3\$s", reference, speed, other)
        }
    }
    comparison.row(ComparisonMetric.Duration)?.deltas?.get(otherIndex)?.let { delta ->
        val duration = formatElapsedTime(abs(delta))
        return when {
            abs(delta) < 60 -> tr("%1\$s and %2\$s had a similar duration", reference, other)
            delta < 0 -> tr("%1\$s: %2\$s longer than %3\$s", reference, duration, other)
            else -> tr("%1\$s: %2\$s shorter than %3\$s", reference, duration, other)
        }
    }
    return tr("%1\$s compared with %2\$s", reference, other)
}

@Composable
private fun heartRateSentence(comparison: ActivityComparison, otherIndex: Int): String? {
    val delta = comparison.row(ComparisonMetric.AvgHeartRate)?.deltas?.get(otherIndex)?.roundToInt() ?: return null
    return when {
        abs(delta) <= 3 -> tr("Similar average heart rate.")
        delta < 0 -> tr("Average heart rate %s bpm higher.", -delta)
        else -> tr("Average heart rate %s bpm lower.", delta)
    }
}

@Composable
private fun MetricRow(
    row: ComparisonRow,
    items: List<ComparedActivity>,
    referenceIndex: Int,
    similarDistance: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = PulseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            metricLabel(row.metric),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = PulseColors.TextMuted,
        )
        row.values.forEachIndexed { index, value ->
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(
                    metricValue(row.metric, value, items[index].activity),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = PulseColors.Text,
                )
                val delta = row.deltas[index]
                if (index != referenceIndex && delta != null) {
                    val faster = when (row.metric) {
                        ComparisonMetric.Pace -> delta.roundToInt() < 0
                        ComparisonMetric.Speed -> delta >= 0.05
                        else -> false
                    }
                    Text(
                        metricDelta(row.metric, delta),
                        style = MaterialTheme.typography.labelSmall,
                        // Only pace and speed over a similar distance have a clear "better".
                        color = if (faster && similarDistance) PulseColors.Green else PulseColors.TextMuted,
                    )
                }
            }
        }
    }
}

private fun metricLabel(metric: ComparisonMetric): String = when (metric) {
    ComparisonMetric.Pace -> "Avg pace"
    ComparisonMetric.Speed -> "Avg speed"
    ComparisonMetric.AvgHeartRate -> "Avg HR"
    ComparisonMetric.MaxHeartRate -> "Max HR"
    ComparisonMetric.Distance -> "Distance"
    ComparisonMetric.Duration -> "Duration"
    ComparisonMetric.Ascent -> "Ascent"
    ComparisonMetric.Cadence -> "Avg cadence"
    ComparisonMetric.Power -> "Avg power"
    ComparisonMetric.Calories -> "Calories"
    ComparisonMetric.ExerciseLoad -> "Exercise load"
}

private fun cadenceUnit(activity: ActivityEntity): String =
    if (categoryForSport(activity.sport, activity.subSport) == SportCategory.Ride) "rpm" else "spm"

private fun metricValue(metric: ComparisonMetric, value: Double?, activity: ActivityEntity): String {
    if (value == null) return "—"
    return when (metric) {
        ComparisonMetric.Pace -> formatPaceSeconds(value)
        ComparisonMetric.Speed -> formatSpeed(value)
        ComparisonMetric.AvgHeartRate, ComparisonMetric.MaxHeartRate -> "%.0f bpm".format(value)
        ComparisonMetric.Distance -> formatDistanceKm(value)
        ComparisonMetric.Duration -> formatElapsedTime(value)
        ComparisonMetric.Ascent -> formatMeters(value)
        ComparisonMetric.Cadence -> "%.0f %s".format(value, cadenceUnit(activity))
        ComparisonMetric.Power -> "%.0f W".format(value)
        ComparisonMetric.Calories -> "%.0f kcal".format(value)
        ComparisonMetric.ExerciseLoad -> "%.0f".format(value)
    }
}

@Composable
private fun metricDelta(metric: ComparisonMetric, delta: Double): String {
    fun signed(magnitude: String, zero: Boolean): String =
        if (zero) "=" else (if (delta > 0) "+" else "−") + magnitude
    val size = abs(delta)
    val whole = size.roundToInt()
    return when (metric) {
        ComparisonMetric.Pace -> when {
            whole == 0 -> "="
            delta < 0 -> tr("%s faster", secondsLabel(whole))
            else -> tr("%s slower", secondsLabel(whole))
        }
        ComparisonMetric.Speed -> when {
            size < 0.05 -> "="
            delta > 0 -> tr("%s faster", "%.1f km/h".format(size))
            else -> tr("%s slower", "%.1f km/h".format(size))
        }
        ComparisonMetric.Distance -> signed("%.2f km".format(size / 1000.0), size < 5.0)
        ComparisonMetric.Duration -> signed(formatElapsedTime(size), size < 1.0)
        else -> signed("$whole", whole == 0)
    }
}

/** `12 s`, or `1:05` once the difference reaches a minute. */
private fun secondsLabel(seconds: Int): String =
    if (seconds < 60) "$seconds s" else formatElapsedTime(seconds.toDouble())

@Composable
private fun CompareZones(items: List<ComparedActivity>, labels: List<String>, maxHeartRate: Int?) {
    val zones = remember(items, maxHeartRate) {
        items.map { item ->
            // Same rule as the activity detail: the configured max HR wins.
            if (maxHeartRate != null) {
                HeartRateZones.zones(
                    item.insights.samples.map { HeartRateZoneSample(it.timestamp, it.heartRate) },
                    maxHeartRate,
                )
            } else {
                item.insights.hrZones
            }
        }
    }
    if (zones.all { it == null }) return
    val description = tr("Time in heart-rate zones")
    PulseCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PulseSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(PulseSpacing.md),
        ) {
            Text("Heart-rate zones", style = MaterialTheme.typography.titleSmall, color = PulseColors.Text)
            zones.forEachIndexed { index, set ->
                Text(
                    labels[index],
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = ComparisonColors[index],
                )
                if (set == null) {
                    Text("Not recorded", style = MaterialTheme.typography.labelSmall, color = PulseColors.TextMuted)
                } else {
                    val percentages = set.zones.map { it.percent }
                    ZoneBar(percentages = percentages, contentDescription = "$description, ${labels[index]}")
                    ZoneLegend(percentages = percentages)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Charts
// ---------------------------------------------------------------------------

private enum class CompareChart(
    val title: String,
    val unit: String,
    val sportSpecific: Boolean,
    val invertY: Boolean = false,
    val selector: (ActivitySample) -> Double?,
) {
    Pace(
        "Pace", "min/km", sportSpecific = true, invertY = true,
        selector = { sample -> sample.speedMps?.takeIf { it >= 1.0 }?.let { 1000.0 / it } },
    ),
    Speed("Speed", "km/h", sportSpecific = true, selector = { it.speedMps?.times(3.6) }),
    HeartRate("Heart rate", "bpm", sportSpecific = false, selector = { it.heartRate?.toDouble() }),
    Elevation("Elevation", "m", sportSpecific = true, selector = { it.altitudeMeters }),
    Cadence("Cadence", "", sportSpecific = true, selector = { it.cadenceSpm }),
    Power("Power", "W", sportSpecific = true, selector = { it.powerW }),
}

private fun comparePoints(
    insights: ActivityInsights,
    chart: CompareChart,
    useDistance: Boolean,
): List<ChartPoint> = downsample(
    insights.samples.mapNotNull { sample ->
        val y = chart.selector(sample) ?: return@mapNotNull null
        val x = (if (useDistance) sample.distanceMeters?.div(1000.0) else sample.elapsedSeconds)
            ?: return@mapNotNull null
        if (x.isFinite() && y.isFinite()) ChartPoint(x.toFloat(), y.toFloat()) else null
    }.sortedBy { it.x },
    600,
)

@Composable
private fun CompareCharts(items: List<ComparedActivity>, labels: List<String>) {
    val oneSport = ActivityComparisons.sameSport(items[0].activity, items[1].activity)
    val isRide = categoryForSport(items[0].activity.sport, items[0].activity.subSport) == SportCategory.Ride
    // Distance only lines up workouts of the same sport.
    val distanceAvailable = oneSport && items.all { item ->
        item.insights.session.distanceMeters > 0.0 &&
            item.insights.samples.count { it.distanceMeters != null } >= 2
    }
    // Offer only the charts that every workout can fill.
    val charts = remember(items) {
        CompareChart.entries.filter { chart ->
            (oneSport || !chart.sportSpecific) &&
                !(chart == CompareChart.Pace && isRide) &&
                !(chart == CompareChart.Speed && !isRide) &&
                items.all { item ->
                    val values = item.insights.samples.mapNotNull(chart.selector)
                    values.size >= 2 && values.any { it != 0.0 }
                }
        }
    }
    if (charts.isEmpty()) {
        EmptyState(
            title = "No shared charts",
            message = "These workouts have no recorded metric in common to overlay.",
        )
        return
    }
    var chartName by rememberSaveable { mutableStateOf(charts.first().name) }
    var axis by rememberSaveable { mutableIntStateOf(0) }
    val chart = charts.firstOrNull { it.name == chartName } ?: charts.first()
    val useDistance = distanceAvailable && axis == 0

    if (distanceAvailable) {
        SegmentedControl(
            options = listOf("Distance", "Time"),
            selectedIndex = axis,
            onSelected = { axis = it },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(PulseSpacing.md),
    ) {
        charts.forEach { option ->
            PillChip(label = option.title, selected = option == chart, onClick = { chartName = option.name })
        }
    }
    PulseCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = PulseSpacing.lg, vertical = PulseSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(PulseSpacing.md),
        ) {
            Text(chart.title, style = MaterialTheme.typography.titleSmall, color = PulseColors.Text)
            val series = remember(items, chart, useDistance, labels) {
                items.mapIndexed { index, item ->
                    InteractiveSeries(
                        labels[index],
                        ComparisonColors[index],
                        comparePoints(item.insights, chart, useDistance),
                    )
                }
            }
            // A new metric or axis starts from the full range.
            key(chart, useDistance) {
                InteractiveChart(
                    series = series,
                    height = 240.dp,
                    unit = if (chart == CompareChart.Cadence) cadenceUnit(items[0].activity) else chart.unit,
                    xTitle = if (useDistance) "Distance (km)" else "Elapsed",
                    xValueFormatter = if (useDistance) {
                        { value -> "%.1f".format(value) }
                    } else {
                        { value -> formatElapsedTick(value) }
                    },
                    yValueFormatter = when (chart) {
                        CompareChart.Pace -> { value -> formatPaceAxis(value) }
                        CompareChart.Speed -> { value -> "%.1f".format(value) }
                        else -> { value -> "%.0f".format(value) }
                    },
                    invertY = chart.invertY,
                    fill = false,
                    accessibility = "${tr(chart.title)}: ${labels.joinToString(", ")}",
                    title = chart.title,
                    fullscreenLegend = labels.zip(ComparisonColors),
                )
            }
            if (chart == CompareChart.Pace) {
                Text(
                    "Faster pace is higher on the chart. Derived from the recorded speed samples.",
                    style = MaterialTheme.typography.labelSmall,
                    color = PulseColors.TextMuted,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Entry point and picker
// ---------------------------------------------------------------------------

@Composable
internal fun CompareEntryCard(onClick: () -> Unit) {
    CompactCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(
            modifier = Modifier.padding(horizontal = PulseSpacing.xl, vertical = PulseSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PulseSpacing.lg),
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.CompareArrows,
                contentDescription = null,
                tint = PulseColors.Accent,
                modifier = Modifier.size(22.dp),
            )
            Text(
                "Compare with another workout",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = PulseColors.Text,
            )
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = PulseColors.TextMuted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComparePickerSheet(
    reference: ActivityEntity,
    activities: List<ActivityEntity>,
    loadStartPoints: suspend (List<Long>) -> Map<Long, ActivityStartPoint>,
    onPick: (ActivityEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    var startPoints by remember(reference.id) { mutableStateOf<Map<Long, ActivityStartPoint>>(emptyMap()) }
    LaunchedEffect(reference.id, activities) {
        val ids = activities.filter { ActivityComparisons.isSimilar(reference, it) }.map { it.id }
        // The start point only refines the suggestions, so the list works without it.
        startPoints = try {
            loadStartPoints((ids + reference.id).distinct())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        }
    }
    val candidates = remember(reference, activities, startPoints) {
        ActivityComparisons.candidates(reference, activities, startPoints)
    }
    val empty = candidates.similar.isEmpty() && candidates.sameSport.isEmpty() && candidates.otherSports.isEmpty()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = PulseColors.Background,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(
                start = PulseSpacing.xxl,
                end = PulseSpacing.xxl,
                bottom = PulseSpacing.tabBarHeight,
            ),
            verticalArrangement = Arrangement.spacedBy(PulseSpacing.md),
        ) {
            item {
                Text("Compare with…", style = MaterialTheme.typography.titleLarge, color = PulseColors.Text)
            }
            if (empty) {
                item {
                    EmptyState(
                        title = "Nothing to compare yet",
                        message = "Record or import at least one more workout.",
                    )
                }
            }
            pickerSection("Similar to this one", candidates.similar, reference, startPoints, onPick)
            pickerSection("Same sport", candidates.sameSport, reference, startPoints, onPick)
            pickerSection("Other sports", candidates.otherSports, reference, startPoints, onPick)
        }
    }
}

private fun LazyListScope.pickerSection(
    title: String,
    activities: List<ActivityEntity>,
    reference: ActivityEntity,
    startPoints: Map<Long, ActivityStartPoint>,
    onPick: (ActivityEntity) -> Unit,
) {
    if (activities.isEmpty()) return
    item(key = title) {
        Text(
            title,
            modifier = Modifier.padding(top = PulseSpacing.md),
            style = MaterialTheme.typography.labelMedium,
            color = PulseColors.TextMuted,
        )
    }
    items(activities, key = { it.id }) { activity ->
        CompactCard(modifier = Modifier.fillMaxWidth(), onClick = { onPick(activity) }) {
            Column(modifier = Modifier.padding(horizontal = PulseSpacing.lgPlus, vertical = PulseSpacing.mdPlus)) {
                Text(
                    "${tr(activityTitle(activity))} · ${formatDate(activity.startTime)}",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = PulseColors.Text,
                )
                Text(
                    listOfNotNull(
                        activity.distanceMeters.takeIf { it > 0.0 }?.let { formatDistanceKm(it) },
                        formatElapsedTime(activity.durationSeconds),
                        tr("same starting point").takeIf {
                            ActivityComparisons.sameStart(startPoints[reference.id], startPoints[activity.id])
                        },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = PulseColors.TextMuted,
                )
            }
        }
    }
}
