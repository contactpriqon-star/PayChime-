package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.tax.formatInr
import com.example.ui.theme.MonoFontFamily
import com.example.viewmodel.DailyBucket
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Native Jetpack Compose interactive combo Area + Bar chart for Room-backed transaction analytics.
 * Supports tap-to-inspect tooltips, horizontal dashed gridlines, and dynamic INR Y-axis ticks.
 */
@Composable
fun InteractiveRevenueChart(
    buckets: List<DailyBucket>,
    rangeLabel: String,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) {
        Text(
            text = "No Room transactions recorded in $rangeLabel.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(vertical = 20.dp),
        )
        return
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val barTrackColor = MaterialTheme.colorScheme.surfaceVariant
    val surfaceColor = MaterialTheme.colorScheme.surface

    val maxAmount = max(buckets.maxOf { it.amountPaise }, 100L)
    val defaultSelection = remember(buckets) {
        val peakIdx = buckets.indices.maxByOrNull { buckets[it].amountPaise } ?: buckets.lastIndex
        if (buckets[peakIdx].amountPaise > 0L) peakIdx else buckets.lastIndex
    }
    var selectedIndex by remember(buckets) { mutableIntStateOf(defaultSelection) }
    val safeIndex = selectedIndex.coerceIn(0, buckets.lastIndex)
    val activeBucket = buckets[safeIndex]

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Interactive Inspector Banner (updates on tap)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, primaryColor.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${activeBucket.label} • $rangeLabel",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${activeBucket.count} payment(s) • Tap chart bars to inspect",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = formatInr(activeBucket.amountPaise),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = primaryColor,
                )
            }
        }

        // Y-axis max / mid scale labels + interactive Canvas
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .width(54.dp)
                    .height(172.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = compactInrLabel(maxAmount),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    text = compactInrLabel(maxAmount / 2L),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    text = "₹0",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(172.dp)
                    .pointerInput(buckets) {
                        detectTapGestures { offset ->
                            val step = size.width / buckets.size.toFloat().coerceAtLeast(1f)
                            val idx = (offset.x / step).toInt().coerceIn(0, buckets.lastIndex)
                            selectedIndex = idx
                        }
                    }
            ) {
                val topPad = 14.dp.toPx()
                val bottomPad = 10.dp.toPx()
                val chartHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                val count = buckets.size
                val slotWidth = size.width / count.toFloat()

                // Horizontal dashed gridlines
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                listOf(0f, 0.5f, 1f).forEach { frac ->
                    val y = topPad + chartHeight * frac
                    drawLine(
                        color = gridColor.copy(alpha = 0.75f),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashEffect,
                    )
                }

                // Compute data point centers
                val points = buckets.mapIndexed { idx, bucket ->
                    val ratio = (bucket.amountPaise.toFloat() / maxAmount.toFloat()).coerceIn(0f, 1f)
                    val cx = idx * slotWidth + slotWidth / 2f
                    val cy = topPad + chartHeight * (1f - ratio)
                    Offset(cx, cy)
                }

                // Draw rounded background + value bars
                val barWidth = (slotWidth * 0.44f).coerceIn(8.dp.toPx(), 28.dp.toPx())
                buckets.forEachIndexed { idx, bucket ->
                    val ratio = (bucket.amountPaise.toFloat() / maxAmount.toFloat()).coerceIn(0f, 1f)
                    val barHeight = (chartHeight * ratio).coerceAtLeast(if (bucket.amountPaise > 0L) 4.dp.toPx() else 0f)
                    val left = idx * slotWidth + (slotWidth - barWidth) / 2f
                    val isSelected = idx == safeIndex

                    drawRoundRect(
                        color = barTrackColor.copy(alpha = if (isSelected) 0.7f else 0.35f),
                        topLeft = Offset(left, topPad),
                        size = Size(barWidth, chartHeight),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )

                    if (barHeight > 0f) {
                        drawRoundRect(
                            color = if (isSelected) primaryColor else primaryColor.copy(alpha = 0.34f),
                            topLeft = Offset(left, topPad + chartHeight - barHeight),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                        )
                    }
                }

                // Draw smooth cubic Bezier area & trend line when >= 2 buckets
                if (points.size >= 2) {
                    val linePath = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        for (i in 0 until points.lastIndex) {
                            val p0 = points[i]
                            val p1 = points[i + 1]
                            val midX = (p0.x + p1.x) / 2f
                            cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                        }
                    }

                    val fillPath = Path().apply {
                        addPath(linePath)
                        lineTo(points.last().x, topPad + chartHeight)
                        lineTo(points.first().x, topPad + chartHeight)
                        close()
                    }

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                secondaryColor.copy(alpha = 0.24f),
                                secondaryColor.copy(alpha = 0.02f),
                            ),
                            startY = topPad,
                            endY = topPad + chartHeight,
                        ),
                    )

                    drawPath(
                        path = linePath,
                        color = secondaryColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                }

                // Draw selection crosshair + data point markers
                points.forEachIndexed { idx, pt ->
                    val isSelected = idx == safeIndex
                    if (isSelected) {
                        drawLine(
                            color = primaryColor.copy(alpha = 0.5f),
                            start = Offset(pt.x, topPad),
                            end = Offset(pt.x, topPad + chartHeight),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                        drawCircle(
                            color = secondaryColor,
                            radius = 6.dp.toPx(),
                            center = pt,
                        )
                        drawCircle(
                            color = surfaceColor,
                            radius = 3.dp.toPx(),
                            center = pt,
                        )
                    } else if (buckets[idx].amountPaise > 0L) {
                        drawCircle(
                            color = secondaryColor,
                            radius = 3.dp.toPx(),
                            center = pt,
                        )
                    }
                }
            }
        }

        // X-axis bucket labels (sparsified cleanly when > 8 buckets)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 54.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val step = if (buckets.size > 8) ((buckets.size - 1) / 5).coerceAtLeast(1) else 1
            buckets.forEachIndexed { idx, bucket ->
                val showLabel = idx == 0 || idx == buckets.lastIndex || idx == safeIndex || idx % step == 0
                if (showLabel) {
                    Text(
                        text = bucket.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (idx == safeIndex) FontWeight.Bold else FontWeight.Normal,
                        color = if (idx == safeIndex) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Native Jetpack Compose Donut Chart for UPI App / Channel Revenue Distribution.
 */
@Composable
fun UpiChannelDonutChart(
    slices: List<Pair<String, Long>>,
    modifier: Modifier = Modifier,
) {
    if (slices.isEmpty()) return

    val total = slices.sumOf { it.second }.coerceAtLeast(1L)
    val palette = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.secondary,
        Color(0xFF0EA5E9),
        Color(0xFFF59E0B),
        Color(0xFFEC4899),
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier.size(124.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(124.dp)) {
                val strokeWidth = 18.dp.toPx()
                val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                var startAngle = -90f

                slices.forEachIndexed { idx, (_, amount) ->
                    val sweep = (amount.toFloat() / total.toFloat()) * 360f
                    val gap = if (slices.size > 1) 2.5f else 0f
                    drawArc(
                        color = palette[idx % palette.size],
                        startAngle = startAngle + gap / 2f,
                        sweepAngle = (sweep - gap).coerceAtLeast(1f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                    )
                    startAngle += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Total",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = compactInrLabel(total),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            slices.take(6).forEachIndexed { idx, (appName, amount) ->
                val pct = ((amount.toDouble() / total.toDouble()) * 100.0).roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(palette[idx % palette.size])
                        )
                        Text(
                            text = "$appName ($pct%)",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = formatInr(amount, includeDecimals = false),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private fun compactInrLabel(amountPaise: Long): String {
    val rupees = amountPaise / 100.0
    return when {
        rupees >= 100_000.0 -> "₹${String.format(Locale.US, "%.1fL", rupees / 100_000.0)}"
        rupees >= 1_000.0 -> "₹${String.format(Locale.US, "%.1fk", rupees / 1_000.0)}"
        else -> "₹${rupees.roundToInt()}"
    }
}
