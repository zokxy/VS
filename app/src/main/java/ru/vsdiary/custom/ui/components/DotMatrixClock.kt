package ru.vsdiary.custom.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val DOT_FONT = mapOf(
    '0' to listOf("01110", "10001", "10011", "10101", "11001", "10001", "01110"),
    '1' to listOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
    '2' to listOf("01110", "10001", "00001", "00110", "01000", "10000", "11111"),
    '3' to listOf("01110", "10001", "00001", "00110", "00001", "10001", "01110"),
    '4' to listOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
    '5' to listOf("11111", "10000", "11110", "00001", "00001", "10001", "01110"),
    '6' to listOf("00110", "01000", "10000", "11110", "10001", "10001", "01110"),
    '7' to listOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
    '8' to listOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
    '9' to listOf("01110", "10001", "10001", "01111", "00001", "00010", "01100"),
    ':' to listOf("000", "010", "010", "000", "010", "010", "000")
)

@Composable
fun DotMatrixClock(
    activeColor: Color,
    dimColor: Color = Color(0xFF1F1F22),
    modifier: Modifier = Modifier
) {
    var timeStr by remember { mutableStateOf(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))) }
    var colonOn by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        while (true) {
            timeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
            colonOn = !colonOn
            delay(1000)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
    ) {
        val glyphs = timeStr.map { DOT_FONT[it] ?: DOT_FONT['0']!! }
        val totalCols = glyphs.sumOf { it[0].length } + (glyphs.size - 1) * 1
        val rows = 7
        val stepX = size.width / totalCols
        val stepY = size.height / rows
        val step = minOf(stepX, stepY)
        val radius = step * 0.34f

        val startX = (size.width - step * totalCols) / 2f + step / 2f
        val startY = (size.height - step * rows) / 2f + step / 2f

        var colOffset = 0
        glyphs.forEachIndexed { idx, glyph ->
            val isColon = timeStr[idx] == ':'
            val w = glyph[0].length
            for (r in 0 until rows) {
                for (c in 0 until w) {
                    val lit = glyph[r][c] == '1' && (!isColon || colonOn)
                    val cx = startX + (colOffset + c) * step
                    val cy = startY + r * step
                    drawCircle(
                        color = if (lit) activeColor else dimColor,
                        radius = radius,
                        center = Offset(cx, cy)
                    )
                }
            }
            colOffset += w + 1
        }
    }
}
