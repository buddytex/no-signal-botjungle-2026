package com.overthinker.bot.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min

@Composable
fun RobotFace(
    emotion: String,
    thinking: Boolean,
    modifier: Modifier = Modifier,
    talking: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "face-idle")
    val blink by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 4_800
                1f at 0
                1f at 4_200
                0.06f at 4_275
                1f at 4_390
                1f at 4_800
            },
            repeatMode = RepeatMode.Restart
        ),
        label = "natural-blink"
    )
    val scan by transition.animateFloat(
        initialValue = -0.5f,
        targetValue = 0.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(2_200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eye-scan"
    )
    val mouthPulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(260, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "speech-mouth"
    )
    val openTarget = if (emotion == "SLEEPING") 0.04f else 1f
    val open by animateFloatAsState(openTarget, tween(360), label = "expression-transition")
    val targetEyeColor = when (emotion) {
        "ANXIOUS", "CONFUSED", "REGRETTING" -> Amber
        "EXCITED", "CONFIDENT" -> Green
        "SLEEPING" -> Muted
        else -> Cyan
    }
    val eyeColor by animateColorAsState(targetEyeColor, tween(420), label = "emotion-color")
    val scanOffset = if (thinking && !talking) scan else 0f
    val eyeScaleTarget = when (emotion) {
        "CURIOUS", "EXCITED" -> 1.15f
        "ANXIOUS", "REGRETTING" -> 0.82f
        else -> 1f
    }
    val eyeScale by animateFloatAsState(eyeScaleTarget, tween(360), label = "eye-expression")

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(206.dp)
            .shadow(16.dp, RoundedCornerShape(26.dp))
            .clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF142733), Color(0xFF0D151D), Color(0xFF101C27))))
            .border(1.dp, Cyan.copy(alpha = 0.24f), RoundedCornerShape(26.dp))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            for (x in 0..10) {
                val px = w * x / 10f
                drawLine(Color.White.copy(alpha = 0.025f), Offset(px, 0f), Offset(px, h), 1f)
            }
            for (y in 0..6) {
                val py = h * y / 6f
                drawLine(Color.White.copy(alpha = 0.025f), Offset(0f, py), Offset(w, py), 1f)
            }
            drawCircle(Cyan.copy(alpha = 0.07f), h * 0.42f, Offset(w / 2f, h * 0.48f), style = Stroke(1.dp.toPx()))
            drawCircle(Cyan.copy(alpha = 0.04f), h * 0.34f, Offset(w / 2f, h * 0.48f), style = Stroke(1.dp.toPx()))

            val eyeWidth = min(w * 0.24f, 132.dp.toPx())
            val regularHeight = h * 0.29f * eyeScale
            val eyeGap = w * 0.10f
            val startX = w / 2f - eyeGap / 2f - eyeWidth
            val top = h * 0.47f
            val leftExtraHeight = if (emotion == "CONFUSED") -h * 0.045f else 0f
            val rightExtraHeight = if (emotion == "CONFUSED") h * 0.045f else 0f
            listOf(
                startX to leftExtraHeight,
                (w / 2f + eyeGap / 2f) to rightExtraHeight
            ).forEachIndexed { index, (x, extraHeight) ->
                val eyeHeight = (regularHeight + extraHeight).coerceAtLeast(h * 0.05f) * open * blink
                val y = when (emotion) {
                    "REGRETTING" -> top + h * 0.055f
                    "ANXIOUS" -> top + h * 0.02f
                    else -> top
                }
                val radius = (eyeHeight / 2f).coerceAtLeast(2.dp.toPx())
                drawRoundRect(
                    color = eyeColor.copy(alpha = if (emotion == "SLEEPING") 0.08f else 0.13f),
                    topLeft = Offset(x - 7.dp.toPx(), y - 7.dp.toPx()),
                    size = Size(eyeWidth + 14.dp.toPx(), eyeHeight + 14.dp.toPx()),
                    cornerRadius = CornerRadius(radius + 7.dp.toPx())
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(eyeColor.copy(alpha = 0.96f), eyeColor)),
                    topLeft = Offset(x, y),
                    size = Size(eyeWidth, eyeHeight),
                    cornerRadius = CornerRadius(radius)
                )
                if (emotion != "SLEEPING" && eyeHeight > 8.dp.toPx()) {
                    val gazeX = when {
                        emotion == "REGRETTING" -> -eyeWidth * 0.08f
                        thinking -> eyeWidth * 0.12f * scanOffset
                        else -> eyeWidth * 0.025f * scanOffset
                    }
                    val gazeY = if (emotion == "REGRETTING") eyeHeight * 0.12f else 0f
                    val pupilRadius = (eyeHeight * 0.20f).coerceAtMost(eyeWidth * 0.11f)
                    drawCircle(
                        color = Color(0xFF0A2025).copy(alpha = 0.78f),
                        radius = pupilRadius,
                        center = Offset(
                            x + eyeWidth * (if (index == 0) 0.62f else 0.38f) + gazeX,
                            y + eyeHeight * 0.54f + gazeY
                        )
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.8f),
                        radius = eyeHeight * 0.045f,
                        center = Offset(x + eyeWidth * 0.29f, y + eyeHeight * 0.27f)
                    )
                }
            }
            val mouthWidth = 28.dp.toPx()
            val mouthHeight = if (talking) 3.dp.toPx() + mouthPulse * 5.dp.toPx() else 2.dp.toPx()
            drawRoundRect(
                color = eyeColor.copy(alpha = if (talking) 0.9f else 0.55f),
                topLeft = Offset(w / 2f - mouthWidth / 2f, h * 0.76f - mouthHeight / 2f),
                size = Size(mouthWidth, mouthHeight),
                cornerRadius = CornerRadius(mouthHeight)
            )
        }
        Text(
            "◉  VISUAL CORE",
            modifier = Modifier.align(Alignment.TopStart).padding(14.dp),
            color = Muted,
            fontSize = 8.sp,
            letterSpacing = 1.1.sp
        )
        Text(
            when {
                talking -> "SPEAKING"
                thinking -> "SCANNING"
                else -> "V.01"
            },
            modifier = Modifier.align(Alignment.TopEnd).padding(14.dp),
            color = if (thinking || talking) Cyan else Muted,
            fontSize = 8.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("CURRENT MOOD", color = Muted, fontSize = 8.sp, letterSpacing = 1.8.sp)
            Text(emotion, color = eyeColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        }
    }
}
