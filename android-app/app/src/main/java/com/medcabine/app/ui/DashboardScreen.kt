package com.medcabine.app.ui

import com.medcabine.app.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Path
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medcabine.app.data.DashboardMonth
import com.medcabine.app.data.DashboardSnapshot
import com.medcabine.app.data.MoneyAmount
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.ui.theme.MedCabineControlSize
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun DashboardScreen(
    workspace: WorkspaceEntity,
    viewModel: DashboardViewModel,
    onBack: () -> Unit
) {
    val dashboardFlow = remember(workspace.id) { viewModel.observeDashboard(workspace.id) }
    val snapshot by dashboardFlow.collectAsStateWithLifecycle(initialValue = null)

    Scaffold(
        topBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                Text(stringResource(R.string.dashboard_title), style = MaterialTheme.typography.headlineSmall)
                Text(workspace.name + " · " + workspace.currencyCode, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        if (snapshot == null) {
            Column(Modifier.fillMaxSize().padding(padding).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.dashboard_loading))
            }
        } else {
            DashboardContent(
                modifier = Modifier.fillMaxSize().padding(padding),
                snapshot = snapshot!!,
                currency = workspace.currencyCode
            )
        }
    }
}

@Composable
private fun DashboardContent(
    modifier: Modifier,
    snapshot: DashboardSnapshot,
    currency: String
) {
    val current = snapshot.currentMonth
    val metrics = listOf(
        Metric(stringResource(R.string.month_income), current.incomeAmountMinor, MaterialTheme.colorScheme.primary),
        Metric(stringResource(R.string.month_purchases), current.purchaseAmountMinor, MaterialTheme.colorScheme.tertiary),
        Metric(stringResource(R.string.month_expenses), current.expenseAmountMinor, MaterialTheme.colorScheme.error),
        Metric(stringResource(R.string.month_payments), current.paymentAmountMinor, MaterialTheme.colorScheme.secondary),
        Metric(stringResource(R.string.month_sales), current.saleAmountMinor, MaterialTheme.colorScheme.onSurfaceVariant),
        Metric(stringResource(R.string.month_transfers_in), current.incomingTransferAmountMinor, MaterialTheme.colorScheme.primary),
        Metric(stringResource(R.string.month_transfers_out), current.outgoingTransferAmountMinor, MaterialTheme.colorScheme.error)
    )

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(stringResource(R.string.month_overview, current.month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))), style = MaterialTheme.typography.titleMedium)
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(metrics[0], currency, Modifier.weight(1f))
                    MetricCard(metrics[1], currency, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(metrics[2], currency, Modifier.weight(1f))
                    MetricCard(metrics[3], currency, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(metrics[4], currency, Modifier.weight(1f))
                    Box(Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(metrics[5], currency, Modifier.weight(1f))
                    MetricCard(metrics[6], currency, Modifier.weight(1f))
                }
            }
        }
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.outstanding_purchases), style = MaterialTheme.typography.titleSmall)
                    Text(
                        MoneyAmount.formatMinorUnits(snapshot.outstandingPurchaseBalanceMinor) + " " + currency,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        stringResource(R.string.outstanding_balance_explanation),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.six_month_trend), style = MaterialTheme.typography.titleMedium)
                    var chartMode by remember { mutableStateOf(DashboardChartMode.BAR) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { chartMode = DashboardChartMode.BAR }, modifier = Modifier.testTag("dashboard-chart-mode-bar")) {
                            Text(
                                stringResource(R.string.chart_bar),
                                color = if (chartMode == DashboardChartMode.BAR) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { chartMode = DashboardChartMode.LINE }, modifier = Modifier.testTag("dashboard-chart-mode-line")) {
                            Text(
                                stringResource(R.string.chart_line),
                                color = if (chartMode == DashboardChartMode.LINE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FinancialChart(snapshot.months, chartMode)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        LegendItem(stringResource(R.string.income), MaterialTheme.colorScheme.primary)
                        LegendItem(stringResource(R.string.purchases), MaterialTheme.colorScheme.tertiary)
                        LegendItem(stringResource(R.string.expenses), MaterialTheme.colorScheme.error)
                        LegendItem(stringResource(R.string.payments_label), MaterialTheme.colorScheme.secondary)
                        LegendItem(stringResource(R.string.sale_title), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            Text(
                stringResource(R.string.dashboard_accounting_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private data class Metric(val title: String, val amount: Long, val color: Color)

@Composable
private fun MetricCard(metric: Metric, currency: String, modifier: Modifier) {
    Card(modifier = modifier, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(metric.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                MoneyAmount.formatMinorUnits(metric.amount) + " " + currency,
                style = MaterialTheme.typography.titleMedium,
                color = metric.color
            )
        }
    }
}

private enum class DashboardChartMode { BAR, LINE }

@Composable
private fun FinancialChart(months: List<DashboardMonth>, mode: DashboardChartMode) {
    val colors = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.error,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.onSurfaceVariant
    )
    val chartBaselineColor = MaterialTheme.colorScheme.outlineVariant
    val chartTag = if (mode == DashboardChartMode.BAR) "dashboard-chart-bar" else "dashboard-chart-line"
    Canvas(Modifier.fillMaxWidth().height(MedCabineControlSize.chartHeight).testTag(chartTag)) {
        val series = listOf(
            months.map { it.incomeAmountMinor },
            months.map { it.purchaseAmountMinor },
            months.map { it.expenseAmountMinor },
            months.map { it.paymentAmountMinor },
            months.map { it.saleAmountMinor }
        )
        val maximum = (series.flatten().maxOrNull() ?: 0L).coerceAtLeast(1L).toDouble()
        val topPadding = 10.dp.toPx()
        val baseline = size.height - 8.dp.toPx()
        val chartHeight = (baseline - topPadding).coerceAtLeast(1f)
        if (mode == DashboardChartMode.BAR) {
            val groupWidth = size.width / months.size
            val barWidth = (groupWidth * 0.15f).coerceAtLeast(3.dp.toPx())
            val gap = 2.dp.toPx()
            months.indices.forEach { index ->
                val totalBarsWidth = barWidth * series.size + gap * (series.size - 1)
                val left = index * groupWidth + (groupWidth - totalBarsWidth) / 2f
                series.forEachIndexed { seriesIndex, amounts ->
                    val amount = amounts[index]
                    val barHeight = (amount.coerceAtLeast(0L).toDouble() / maximum * chartHeight).toFloat()
                    drawRoundRect(
                        color = colors[seriesIndex],
                        topLeft = Offset(left + seriesIndex * (barWidth + gap), baseline - barHeight),
                        size = Size(barWidth, barHeight.coerceAtLeast(if (amount > 0) 2.dp.toPx() else 0f)),
                        cornerRadius = CornerRadius(3.dp.toPx())
                    )
                }
            }
        } else {
            series.forEachIndexed { seriesIndex, amounts ->
                val path = Path()
                amounts.forEachIndexed { index, amount ->
                    val x = if (amounts.size == 1) size.width / 2f else index * size.width / (amounts.size - 1)
                    val y = baseline - (amount.coerceAtLeast(0L).toDouble() / maximum * chartHeight).toFloat()
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path = path, color = colors[seriesIndex], style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx()))
                amounts.forEachIndexed { index, amount ->
                    val x = if (amounts.size == 1) size.width / 2f else index * size.width / (amounts.size - 1)
                    val y = baseline - (amount.coerceAtLeast(0L).toDouble() / maximum * chartHeight).toFloat()
                    drawCircle(color = colors[seriesIndex], radius = 3.dp.toPx(), center = Offset(x, y))
                }
            }
        }
        drawLine(
            color = chartBaselineColor,
            start = Offset(0f, baseline),
            end = Offset(size.width, baseline),
            strokeWidth = 1.dp.toPx()
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        months.forEach { month ->
            Text(
                month.month.format(DateTimeFormatter.ofPattern("MMM", Locale.getDefault())),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(9.dp).background(color, RoundedCornerShape(3.dp)))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}