package com.overthinker.bot.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private val SimulatedContacts = listOf(Offset(.42f, -.32f), Offset(-.55f, .22f), Offset(.18f, .61f))

@Composable
internal fun ThreatRadarScanner(modifier: Modifier = Modifier) {
    val sweep by rememberInfiniteTransition(label = "radar").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1900, easing = LinearEasing)),
        label = "sweep angle"
    )
    Canvas(modifier.semantics { contentDescription = "Fictional threat analysis, simulated radar contacts" }) {
        val origin = Offset(size.width * .45f, size.height * .46f)
        val radius = minOf(size.height * .39f, size.width * .32f)
        if (radius <= 0f) return@Canvas
        val mint = Color(0xFF265B3C)
        val topLeft = origin - Offset(radius, radius)
        val diameter = Size(radius * 2, radius * 2)

        drawMintFaceBackground()

        repeat(4) { ring ->
            drawCircle(mint.copy(alpha = if (ring == 3) .54f else .28f),
                radius * (ring + 1) / 4f, origin, style = Stroke(radius * .009f))
        }
        drawLine(mint.copy(alpha = .30f), origin - Offset(radius, 0f), origin + Offset(radius, 0f))
        drawLine(mint.copy(alpha = .30f), origin - Offset(0f, radius), origin + Offset(0f, radius))

        for (trail in 12 downTo 1) {
            drawArc(mint.copy(alpha = (13 - trail) * .010f), sweep - trail * 5f, 5f,
                useCenter = true, topLeft = topLeft, size = diameter)
        }
        val angle = Math.toRadians(sweep.toDouble())
        val tip = origin + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius
        drawLine(mint, origin, tip, radius * .014f)
        drawCircle(mint, radius * .024f, origin)

        SimulatedContacts.forEach { contact ->
            val bearing = Math.toDegrees(atan2(contact.y, contact.x).toDouble()).toFloat()
            val age = (sweep - bearing + 360f) % 360f
            val strength = (1f - age / 120f).coerceIn(.20f, 1f)
            val point = origin + contact * radius
            val amber = Color(0xFF8E4C17)
            drawCircle(amber.copy(alpha = strength * .22f), radius * .056f, point,
                style = Stroke(radius * .009f))
            drawCircle(amber.copy(alpha = strength), radius * .022f, point)
        }
    }
}
