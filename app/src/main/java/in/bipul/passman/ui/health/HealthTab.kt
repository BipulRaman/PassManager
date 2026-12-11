package `in`.bipul.passman.ui.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.health.HealthReport
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.strengthLabel
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.ui.vault.ItemRow
import `in`.bipul.passman.vault.VaultState

/** Colour representing a [HealthReport]'s score (green, amber, red, or neutral when nothing to check). */
fun healthColor(report: HealthReport, neutral: Color): Color = when {
    report.logins == 0 -> neutral
    report.score >= 90 -> Depth.Success
    report.score >= 60 -> Depth.Warning
    else -> Depth.Danger
}

@Composable
fun HealthScreen(state: VaultState.Open) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val report = remember(state.revision) { HealthReport.of(state.active, StrengthMeter.get(context)) }
    Scaffold(
        topBar = { BackTopBar(title = stringResource(R.string.tab_health), onBack = { app.nav.pop() }) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 32.dp),
        ) {
            if (report.logins == 0) {
                item {
                    EmptyState(R.drawable.ic_health, stringResource(R.string.health_empty_title), stringResource(R.string.health_empty_text), color = Depth.Success)
                }
                return@LazyColumn
            }
            item { ScoreCard(report) }
            if (report.issues == 0) {
                item {
                    EmptyState(R.drawable.ic_check_circle, stringResource(R.string.health_good_title), stringResource(R.string.health_good_text), color = Depth.Success)
                }
            }
            if (report.weak.isNotEmpty()) {
                item { IssueHeader(R.drawable.ic_password, pluralStringResource(R.plurals.health_weak, report.weak.size, report.weak.size), stringResource(R.string.health_weak_text), Depth.Danger) }
                for (w in report.weak) {
                    item(key = "weak-" + w.item.id) {
                        Column {
                            ItemRow(w.item, trailingCopy = false)
                            Text(
                                strengthLabel(w.strength),
                                style = MaterialTheme.typography.labelSmall,
                                color = Depth.strength(w.strength.level),
                                modifier = Modifier.padding(start = 76.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
            }
            if (report.reused.isNotEmpty()) {
                val count = report.reused.sumOf { it.size }
                item { IssueHeader(R.drawable.ic_copy, pluralStringResource(R.plurals.health_reused, count, count), stringResource(R.string.health_reused_text), Depth.Warning) }
                report.reused.forEachIndexed { i, group ->
                    item(key = "reused-head-$i") {
                        Text(
                            pluralStringResource(R.plurals.health_shared_by, group.size, group.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 24.dp, top = 8.dp),
                        )
                    }
                    for (item in group) item(key = "reused-$i-" + item.id) { ItemRow(item, trailingCopy = false) }
                }
            }
            if (report.unsecured.isNotEmpty()) {
                item { IssueHeader(R.drawable.ic_gpp_maybe, pluralStringResource(R.plurals.health_unsecured, report.unsecured.size, report.unsecured.size), stringResource(R.string.health_unsecured_text), Depth.Warning) }
                for (item in report.unsecured) item(key = "http-" + item.id) { ItemRow(item, trailingCopy = false) }
            }
        }
    }
}

@Composable
private fun ScoreCard(report: HealthReport) {
    val color = when {
        report.score >= 90 -> Depth.Success
        report.score >= 60 -> Depth.Warning
        else -> Depth.Danger
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            ScoreRing(report.score, color)
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when {
                            report.score >= 90 -> R.string.health_score_great
                            report.score >= 60 -> R.string.health_score_ok
                            else -> R.string.health_score_poor
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    pluralStringResource(R.plurals.health_checked, report.logins, report.logins),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (report.atRisk.isNotEmpty()) {
                    Text(
                        pluralStringResource(R.plurals.health_at_risk, report.atRisk.size, report.atRisk.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScoreRing(score: Int, color: Color) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(88.dp)) {
            val stroke = 10.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(track, 0f, 360f, false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
            drawArc(
                Brush.sweepGradient(listOf(color.copy(alpha = 0.6f), color)),
                -90f, 360f * score / 100f, false,
                topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        Text("$score", style = MaterialTheme.typography.headlineSmall, color = color)
    }
}

@Composable
private fun IssueHeader(icon: Int, title: String, text: String, color: Color) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 4.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.Start) {
        PassIcon(icon, null, Modifier.size(24.dp), tint = color)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
