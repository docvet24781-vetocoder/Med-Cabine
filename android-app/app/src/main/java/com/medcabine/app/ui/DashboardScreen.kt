package com.medcabine.app.ui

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
                TextButton(onClick = onBack) { Text("← Retour") }
                Text("Tableau de bord", style = MaterialTheme.typography.headlineSmall)
                Text(workspace.name + " · " + workspace.currencyCode, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) { padding ->
        if (snapshot == null) {
            Column(Modifier.fillMaxSize().padding(padding).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Chargement des statistiques…")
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
        Metric("Revenus du mois", current.incomeAmountMinor, MaterialTheme.colorScheme.primary),
        Metric("Achats du mois", current.purchaseAmountMinor, MaterialTheme.colorScheme.tertiary),
        Metric("Dépenses du mois", current.expenseAmountMinor, MaterialTheme.colorScheme.error),
        Metric("Versements du mois", current.paymentAmountMinor, MaterialTheme.colorScheme.secondary)
    )

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Vue d’ensemble · " + current.month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), style = MaterialTheme.typography.titleMedium)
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
            }
        }
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Achats restant à payer", style = MaterialTheme.typography.titleSmall)
                    Text(
                        MoneyAmount.formatMinorUnits(snapshot.outstandingPurchaseBalanceMinor) + " " + currency,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "Solde calculé sur les achats non annulés, moins les versements valides qui leur sont affectés.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Évolution sur 6 mois", style = MaterialTheme.typography.titleMedium)
                    FinancialBarChart(snapshot.months)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        LegendItem("Revenus", MaterialTheme.colorScheme.primary)
                        LegendItem("Achats", MaterialTheme.colorScheme.tertiary)
                        LegendItem("Dépenses", MaterialTheme.colorScheme.error)
                        LegendItem("Versements", MaterialTheme.colorScheme.secondary)
                    }
                }
            }
        }
        item {
            Text(
                "Les achats représentent les montants enregistrés à l’achat. Les versements représentent les paiements réellement saisis : ils sont affichés séparément et ne sont jamais additionnés une seconde fois aux achats.",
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

@Composable
private fun FinancialBarChart(months: List<DashboardMonth>) {
    val colors = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.error,
        MaterialTheme.colorScheme.secondary
    )
    val chartBaselineColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(MedCabineControlSize.chartHeight)) {
        val values = months.flatMap { listOf(it.incomeAmountMinor, it.purchaseAmountMinor, it.expenseAmountMinor, it.paymentAmountMinor) }
        val maximum = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toDouble()
        val groupWidth = size.width / months.size
        val barWidth = (groupWidth * 0.15f).coerceAtLeast(3.dp.toPx())
        val gap = 2.dp.toPx()
        val baseline = size.height - 8.dp.toPx()
        months.forEachIndexed { index, month ->
            val amounts = listOf(month.incomeAmountMinor, month.purchaseAmountMinor, month.expenseAmountMinor, month.paymentAmountMinor)
            val totalBarsWidth = barWidth * 4 + gap * 3
            val left = index * groupWidth + (groupWidth - totalBarsWidth) / 2f
            amounts.forEachIndexed { series, amount ->
                val barHeight = (amount.toDouble() / maximum * (size.height - 20.dp.toPx())).toFloat()
                drawRoundRect(
                    color = colors[series],
                    topLeft = Offset(left + series * (barWidth + gap), baseline - barHeight),
                    size = Size(barWidth, barHeight.coerceAtLeast(if (amount > 0) 2.dp.toPx() else 0f)),
                    cornerRadius = CornerRadius(3.dp.toPx())
                )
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
