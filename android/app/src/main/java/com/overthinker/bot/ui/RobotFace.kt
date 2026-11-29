package com.overthinker.bot.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.round
import kotlin.random.Random

@Composable
internal fun RobotFace(
    requestedExpression: FaceExpression,
    wink: Int,
    modifier: Modifier = Modifier,
    retroEyeScale: Float = 1f,
    retroEyeSpacing: Float = .34f,
    retroMouthScale: Float = 1f,
    showRetroMouth: Boolean = true,
    operationActive: Boolean = false,
    glassesInitiallyLanded: Boolean = false,
    noveltyGlasses: Boolean = false,
    radarEyeOpening: () -> Float = { 1f },
    radarTransition: Boolean = false
) {
    val glassesDrop = remember { Animatable(if (glassesInitiallyLanded) 1f else 0f) }
    val glassesLanded by remember { derivedStateOf { glassesDrop.value >= 1f } }
    val shivering = requestedExpression == FaceExpression.SHIVERING
    val showGlasses = !shivering && requestedExpression != FaceExpression.ALERT &&
        (operationActive || requestedExpression == FaceExpression.OPERATION_MODE ||
            requestedExpression == FaceExpression.TARGET_LOCK)
    val showNoveltyGlasses = !shivering && noveltyGlasses && !showGlasses && requestedExpression != FaceExpression.ALERT &&
        requestedExpression != FaceExpression.SERIOUS_AGENT
    val expression = if (showGlasses && glassesLanded) FaceExpression.SERIOUS_AGENT else requestedExpression
    LaunchedEffect(showGlasses) {
        glassesDrop.animateTo(if (showGlasses) 1f else 0f, tween(if (showGlasses) 420 else 210))
    }
    val quick = expression in setOf(FaceExpression.SHOCKED, FaceExpression.SURPRISED,
        FaceExpression.PANIC, FaceExpression.SHIVERING, FaceExpression.ALERT, FaceExpression.OBSTACLE_SURPRISE)
    val lidTiming = if (quick) 100 else 340
    val mouth = faceMouthPose(expression)
    val mouthWidth by animateFloatAsState(mouth.width, tween(lidTiming), label = "mouth width")
    val mouthBend by animateFloatAsState(mouth.bend, tween(lidTiming), label = "mouth bend")
    val mouthOpening by animateFloatAsState(mouth.opening, tween(lidTiming), label = "mouth opening")
    val mouthTilt by animateFloatAsState(mouth.tilt, tween(lidTiming), label = "mouth tilt")
    val mouthTremor by animateFloatAsState(mouth.tremor, tween(lidTiming), label = "mouth tremor")
    val shiverMouthAlpha by animateFloatAsState(
        if (shivering) 1f else 0f, tween(lidTiming), label = "shivering mouth transition"
    )
    val speakingVariation by animateFloatAsState(
        if (expression == FaceExpression.SPEAKING) .048f else 0f,
        tween(lidTiming), label = "speech aperture variation"
    )
    val eyeMark by animateFloatAsState(
        when (expression) {
            FaceExpression.HAPPY, FaceExpression.AMUSED, FaceExpression.MISSION_SUCCESS -> 1f
            FaceExpression.PANIC, FaceExpression.TERRIFIED -> -1f
            else -> 0f
        },
        tween(lidTiming), label = "eye contour"
    )
    val left by animateFloatAsState(expression.left, tween(lidTiming), label = "left lid")
    val curve by animateFloatAsState(
        when (expression) {
            FaceExpression.HAPPY, FaceExpression.MISSION_SUCCESS -> .55f
            FaceExpression.AMUSED -> .88f
            FaceExpression.SLEEPING -> .78f
            else -> 0f
        },
        tween(320), label = "lid curvature"
    )
    val impact = remember { Animatable(1f) }
    val sparks = remember { Animatable(1f) }
    LaunchedEffect(expression) {
        if (expression == FaceExpression.MIND_BLOWN) {
            sparks.snapTo(0f)
            sparks.animateTo(1f, tween(740))
        } else {
            sparks.snapTo(1f)
        }
    }
    LaunchedEffect(expression) {
        if (expression == FaceExpression.BONK) {
            impact.snapTo(.12f)
            impact.animateTo(1f, tween(420))
        } else {
            impact.snapTo(1f)
        }
    }
    val right by animateFloatAsState(expression.right, tween(lidTiming), label = "right lid")
    val gazeX by animateFloatAsState(expression.gazeX, tween(320), label = "gaze x")
    val gazeY by animateFloatAsState(expression.gazeY, tween(320), label = "gaze y")
    val tilt by animateFloatAsState(expression.tilt, tween(340), label = "lid angle")
    val pupil by animateFloatAsState(expression.pupil, tween(340), label = "pupil")
    val tint by animateColorAsState(expression.tint, tween(420), label = "iris color")
    val blink = remember { Animatable(1f) }
    val leftWink = remember { Animatable(1f) }
    val driftX = remember { Animatable(0f) }
    val driftY = remember { Animatable(0f) }
    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (isActive) {
            if ((coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) == 0f) {
                phase = 0f
                delay(500)
            } else {
                withFrameNanos { phase = ((it - start) % 60_000_000_000L) / 1_000_000_000f }
            }
        }
    }
    LaunchedEffect(expression) {
        blink.snapTo(1f)
        if (expression == FaceExpression.SLEEPING) return@LaunchedEffect
        if (expression in setOf(FaceExpression.SURPRISED, FaceExpression.SHOCKED, FaceExpression.EMBARRASSED)) {
            delay(250)
            blink.animateTo(.05f, tween(52))
            blink.animateTo(1f, tween(85))
        }
        val slow = expression == FaceExpression.RELIEVED || expression in setOf(FaceExpression.REGRETTING, FaceExpression.RECOVERING)
        while (isActive) {
            delay(Random.nextLong(2700, 6500))
            repeat(if (Random.nextInt(if (expression == FaceExpression.AMUSED) 3 else 6) == 0) 2 else 1) {
                blink.animateTo(.04f, tween(if (slow) 145 else 78))
                blink.animateTo(1f, tween(if (slow) 235 else 135))
                delay(90)
            }
        }
    }
    LaunchedEffect(wink) {
        if (wink > 0) {
            leftWink.animateTo(.025f, tween(90))
            leftWink.animateTo(1f, tween(220))
        }
    }
    LaunchedEffect(expression) {
        driftX.snapTo(0f)
        driftY.snapTo(0f)
        if (expression == FaceExpression.SLEEPING) return@LaunchedEffect
        val thinking = expression in setOf(FaceExpression.THINKING, FaceExpression.DEEP_THINKING, FaceExpression.OVERTHINKING)
        while (isActive) {
            delay(if (thinking) 750 else Random.nextLong(3300, 7600))
            if (Random.nextBoolean() || thinking) {
                driftX.animateTo(Random.nextFloat() * .48f - .24f, tween(290))
            } else {
                driftY.animateTo(-.24f, tween(280))
            }
            delay(580)
            driftX.animateTo(0f, tween(330))
            driftY.animateTo(0f, tween(330))
        }
    }
    Canvas(modifier) {
        val recoil = (1f - impact.value) * sin(impact.value * 28f)
        val center = Offset(size.width * (.5f + recoil * .023f), size.height * .47f)
        val unit = min(size.height, size.width * .63f)
        if (unit <= 0f) return@Canvas
        val time = phase
        val breath = sin(time * 1.57f)
        val retroBackground = if (expression == FaceExpression.ALERT) Color(0xFFE7BDB5) else RetroScreen
        drawMintFaceBackground(alert = expression == FaceExpression.ALERT)

        val energy = when (expression) {
            FaceExpression.EXCITED, FaceExpression.HAPPY, FaceExpression.MISCHIEVOUS, FaceExpression.MISSION_SUCCESS -> sin(time * 5f) * .019f
            FaceExpression.PANIC, FaceExpression.MIND_BLOWN -> sin(time * 32f) * .010f
            FaceExpression.ANXIOUS, FaceExpression.SCARED, FaceExpression.OVERWHELMED -> sin(time * 28f) * .005f
            FaceExpression.GLITCHED, FaceExpression.SYSTEM_OVERLOAD -> sin(time * 21f) * .012f
            else -> 0f
        }
        val sweep = sin(time * 2.6f)
        val tactical = requestedExpression == FaceExpression.SCANNING || requestedExpression == FaceExpression.OPERATION_MODE
        val eyeQuiver = if (shivering) shiverWave(time, 7) else 0f
        val eyeTilt = eyeQuiver * 1.4f
        val motionX = when (expression) {
            FaceExpression.SHIVERING -> shiverWave(time, 1) * .08f + shiverWave(time, 2) * .035f
            FaceExpression.PANIC, FaceExpression.PARANOID -> sin(time * 11f) * .36f
            FaceExpression.SCARED -> sin(time * 7f) * .14f
            FaceExpression.SCHEMING -> sin(time * 1.55f) * .34f
            FaceExpression.MISCHIEVOUS -> sin(time * 5.5f) * .15f
            FaceExpression.SCANNING -> sweep * .64f
            FaceExpression.OPERATION_MODE -> sweep * .32f
            FaceExpression.SERIOUS_AGENT -> sin(time * 2.1f) * .37f
            FaceExpression.CONFIDENT, FaceExpression.TARGET_LOCK, FaceExpression.TERRIFIED -> 0f
            else -> driftX.value
        }
        val eyeWidth = unit * .23f * retroEyeScale.coerceIn(.65f, 1.25f)
        val eyeHeight = eyeWidth * (1.48f + breath * .025f)
        val radarAperture = radarEyeOpening()
        val leftBlink = if (radarTransition) radarAperture else blink.value
        val rightBlink = if (radarTransition) radarAperture else 1f - (1f - blink.value) * .94f
        val alternating = if (expression == FaceExpression.OVERTHINKING) sin(time * 3f) * .16f else 0f
        val glitch = expression == FaceExpression.GLITCHING && sin(time * 5f) > .65f
        val flicker = if (glitch && sin(time * 17f) > .15f) .36f else 1f
        val gx = gazeX + motionX
        val gy = gazeY + when (expression) {
            FaceExpression.SHIVERING -> shiverWave(time, 1, .7f) * .055f
            FaceExpression.CONFIDENT, FaceExpression.SERIOUS_AGENT -> 0f
            else -> driftY.value
        }
        val sparkle = when (expression) {
            FaceExpression.EXCITED, FaceExpression.PLEADING, FaceExpression.PROUD,
            FaceExpression.HAPPY, FaceExpression.MISCHIEVOUS, FaceExpression.MISSION_SUCCESS -> true
            else -> false
        }
        val eyesY = center.y + unit * (energy + breath * .005f - .045f)
        val spread = min(size.width * retroEyeSpacing.coerceIn(.24f, .44f) / 2, unit * .52f)
        val glassesSway = if (showNoveltyGlasses) sin(time * 3.2f) else 0f
        val glassesTilt = glassesSway * 23f
        val gazeOffset = gx * .16f * eyeWidth
        val pixel = maxOf(1.dp.toPx(), eyeWidth * .026f)
        val retroGazeX = if (showNoveltyGlasses || showGlasses) {
            gazeOffset + glassesSway * .31f * eyeWidth
        } else {
            round(gazeOffset / pixel) * pixel
        }
        val retroGazeY = gy * eyeHeight * .10f
        val leftEye = Offset(center.x - spread + retroGazeX,
            eyesY + retroGazeY + unit * eyeQuiver * .003f - if (expression == FaceExpression.CURIOUS) unit * .018f else 0f)
        val rightEye = Offset(center.x + spread + retroGazeX,
            eyesY + retroGazeY - unit * eyeQuiver * .0025f + if (expression == FaceExpression.MISCHIEVOUS) unit * .035f else 0f)
        val leftGaze = if (expression == FaceExpression.CONFUSED || expression == FaceExpression.DEEP_THINKING) -.33f else .07f
        val rightGazeY = if (expression == FaceExpression.DEEP_THINKING) gy + .69f else gy
        val lock = requestedExpression == FaceExpression.TARGET_LOCK
        val scan = if (tactical) sweep else null
        if (expression == FaceExpression.MIND_BLOWN && sparks.value < 1f) {
            for (eye in listOf(leftEye, rightEye)) {
                for (ring in 0..1) {
                    val progress = (sparks.value - ring * .18f).coerceIn(0f, 1f)
                    if (progress > 0f) drawCircle(RetroInk.copy(alpha = (1f - progress) * .44f),
                        unit * (.30f + progress * .23f), eye, style = Stroke(unit * .005f))
                }
            }
        }
        drawEye(
            leftEye, eyeWidth, eyeHeight * left * leftBlink * (if (shivering) 1f else leftWink.value) * impact.value * (1f + alternating),
            tilt + glassesTilt + eyeTilt, gx + leftGaze, gy, pupil, sparkle,
            if (shivering) 0f else curve, scan, lock, if (shivering) 0f else eyeMark,
            showPupil = shivering
        )
        fun drawRightEye() {
            drawEye(
                rightEye, eyeWidth, eyeHeight * right * rightBlink * impact.value * flicker * (1f - alternating),
                -tilt - glassesTilt + eyeTilt, gx - .07f, rightGazeY, pupil, sparkle,
                if (shivering) 0f else curve, scan, lock, if (shivering) 0f else eyeMark,
                mirrored = true, showPupil = shivering
            )
        }
        drawRightEye()
        if (glitch) {
            val shift = unit * .042f
            val stripeY = eyesY + unit * .016f
            clipRect(rightEye.x - eyeWidth * .56f, stripeY, rightEye.x + eyeWidth * .60f, stripeY + unit * .033f) {
                drawRect(retroBackground)
                translate(left = shift) { drawRightEye() }
                drawRect(RetroInk.copy(alpha = .15f))
            }
        }
        if (expression == FaceExpression.SYSTEM_OVERLOAD) {
            val offset = unit * (sweep * .17f)
            drawLine(tint.copy(alpha = .28f), center + Offset(-unit * .64f, offset),
                center + Offset(unit * .57f, offset), unit * .012f)
        }

        if (showNoveltyGlasses && glassesDrop.value <= 0f) {
            drawNoveltyGlasses(leftEye, rightEye, eyeWidth, eyeHeight)
        }
        if (!shivering && glassesDrop.value > 0f) {
            drawOperationGlasses(leftEye, rightEye, eyeWidth, eyeHeight, glassesDrop.value,
                if (radarTransition) .36f + radarAperture * .12f else 1f)
        }

        if (showRetroMouth) {
            val mouthUnit = unit * retroMouthScale.coerceIn(.60f, 1.35f)
            val mouthCenter = center + Offset(retroGazeX * .4f, unit * .23f)
            val shiverAlpha = shiverMouthAlpha
            if (shiverAlpha > 0f) drawShiveringMouth(mouthCenter, mouthUnit, time, shiverAlpha)
            if (shiverAlpha < 1f) {
                val breathingOpening = mouthOpening + speakingVariation * shiverWave(time, 4)
                drawRetroMouth(mouthCenter, mouthUnit,
                    MouthPose(mouthWidth, mouthBend, breathingOpening, mouthTilt, mouthTremor), time,
                    alpha = 1f - shiverAlpha)
            }
        }
    }
}

internal data class MouthPose(
    val width: Float,
    val bend: Float = 0f,
    val opening: Float = 0f,
    val tilt: Float = 0f,
    val tremor: Float = 0f
)

internal fun faceMouthPose(expression: FaceExpression): MouthPose = when (expression) {
    FaceExpression.HAPPY, FaceExpression.AMUSED, FaceExpression.MISSION_SUCCESS ->
        MouthPose(.34f, bend = .072f, opening = .047f)
    FaceExpression.EXCITED, FaceExpression.PROUD -> MouthPose(.31f, bend = .060f, opening = .076f)
    FaceExpression.LISTENING -> MouthPose(.16f, opening = .025f)
    FaceExpression.THINKING, FaceExpression.DEEP_THINKING, FaceExpression.OVERTHINKING ->
        MouthPose(.125f, bend = -.013f, tilt = .021f, tremor = .004f)
    FaceExpression.CONFUSED -> MouthPose(.23f, tilt = -.028f, tremor = .019f)
    FaceExpression.ANXIOUS, FaceExpression.PARANOID ->
        MouthPose(.24f, bend = -.046f, opening = .013f, tremor = .013f)
    FaceExpression.SAD, FaceExpression.REGRETTING, FaceExpression.MISSION_FAILURE ->
        MouthPose(.23f, bend = -.060f)
    FaceExpression.SCARED, FaceExpression.TERRIFIED ->
        MouthPose(.19f, bend = -.032f, opening = .09f, tremor = .012f)
    FaceExpression.PANIC -> MouthPose(.24f, bend = -.030f, opening = .069f, tremor = .021f)
    FaceExpression.SURPRISED, FaceExpression.SHOCKED, FaceExpression.MIND_BLOWN ->
        MouthPose(.12f, opening = .114f)
    FaceExpression.SCHEMING, FaceExpression.MISCHIEVOUS, FaceExpression.CONFIDENT ->
        MouthPose(.21f, bend = .029f, tilt = -.022f)
    FaceExpression.SPEAKING -> MouthPose(.19f, opening = .065f)
    FaceExpression.RECOVERING -> MouthPose(.16f, bend = -.010f)
    else -> MouthPose(.16f)
}

private fun DrawScope.drawEye(
    center: Offset, width: Float, height: Float, tilt: Float,
    gazeX: Float, gazeY: Float, pupilSize: Float, sparkle: Boolean,
    curve: Float, scan: Float?, lock: Boolean, mark: Float, mirrored: Boolean = false, showPupil: Boolean = false
) {
    rotate(tilt, center) {
        val x = center.x
        val y = center.y
        val w = width / 2
        val h = height / 2
        val lid = Path().apply {
            moveTo(x - w, y)
            cubicTo(x - w, y - h * .78f, x - w * .53f, y - h, x, y - h)
            cubicTo(x + w * .59f, y - h, x + w, y - h * .66f, x + w, y)
            cubicTo(x + w, y + h * .80f, x + w * .56f, y + h * (1f - curve), x, y + h * (1f - curve * 1.65f))
            cubicTo(x - w * .64f, y + h * (1f - curve), x - w, y + h * .58f, x - w, y)
            close()
        }
        val cell = width * .047f
        if (height < cell) {
            drawRect(RetroInk, center - Offset(w, cell / 2), Size(width, cell))
            return@rotate
        }
        if (kotlin.math.abs(mark) > .52f) {
            val strength = (kotlin.math.abs(mark) - .52f) / .48f
            val direction = if (mirrored) -1f else 1f
            val symbol = Path().apply {
                if (mark > 0f) {
                    moveTo(x - w * .88f, y + h * .36f)
                    quadraticTo(x, y - h * 1.14f * strength, x + w * .88f, y + h * .36f)
                } else {
                    moveTo(x - direction * w * .54f, y - h * .51f)
                    lineTo(x + direction * w * .53f * strength, y)
                    lineTo(x - direction * w * .54f, y + h * .51f)
                }
            }
            drawPath(symbol, RetroInk, style = Stroke(minOf(w * .29f, height * .52f), cap = StrokeCap.Round))
            return@rotate
        }
        val outline = if (scan != null) steppedLid(lid, cell) else lid
        drawPath(outline, RetroInk)
        if (height > width * .18f) {
            clipPath(outline) {
                val iris = center + Offset(gazeX * w * .55f, gazeY * h * .58f)
                val radius = min(w * .56f, h * .72f) * pupilSize
                if (showPupil) {
                    drawCircle(RetroScreen, radius * 1.7f, iris)
                    drawCircle(RetroInk, radius * .68f, iris)
                }
                if (sparkle || pupilSize > 1.35f) {
                    val gleam = min(cell * 1.6f, radius * .24f)
                    drawCircle(RetroScreen, gleam, iris + Offset(-radius * .4f, -radius * .38f))
                }
                if (lock) drawCircle(RetroScreen.copy(alpha = .85f), radius * 1.27f, iris, style = Stroke(w * .028f))
                if (scan != null) {
                    val lineX = x + scan * w
                    drawLine(Color.White.copy(alpha = .48f),
                        Offset(lineX, y - h), Offset(lineX, y + h), w * .023f)
                }
            }
        }
    }
}

private fun steppedLid(path: Path, cell: Float): Path {
    val measure = PathMeasure().apply { setPath(path, forceClosed = true) }
    val columns = (measure.length / (cell * .45f)).toInt().coerceIn(12, 128)
    val stepped = Path()
    var previous = Offset.Zero
    for (index in 0..columns) {
        val point = measure.getPosition(measure.length * index / columns)
        val snapped = Offset(round(point.x / cell) * cell, round(point.y / cell) * cell)
        if (index == 0) {
            stepped.moveTo(snapped.x, snapped.y)
        } else if (snapped != previous) {
            stepped.lineTo(snapped.x, previous.y)
            stepped.lineTo(snapped.x, snapped.y)
        }
        previous = snapped
    }
    stepped.close()
    return stepped
}

private val RetroScreen = Color(0xFFC8E5BD)
private val RetroInk = Color(0xFF102C25)
// Integer frequencies keep the waveform continuous when the face clock wraps each minute.
private fun shiverWave(seconds: Float, hz: Int, phase: Float = 0f): Float =
    sin(seconds * hz * 6.2831855f + phase)

private val shiverMouthX = floatArrayOf(-.17f, -.127f, -.081f, -.036f, .01f, .057f, .102f, .137f, .17f)
private val shiverMouthY = floatArrayOf(-.004f, -.023f, .023f, -.029f, .021f, -.021f, .026f, -.015f, .005f)

internal fun shiverMouthPoint(index: Int, seconds: Float): Offset {
    val quiverX = shiverWave(seconds, 11, index * .52f) * .004f
    val quiverY = shiverWave(seconds, 13, index * .96f) * .006f
    return Offset(shiverMouthX[index] + quiverX, shiverMouthY[index] + quiverY)
}

private fun DrawScope.drawShiveringMouth(center: Offset, unit: Float, seconds: Float, alpha: Float) {
    val path = Path()
    for (index in shiverMouthX.indices) {
        val point = center + shiverMouthPoint(index, seconds) * unit
        if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
    }
    drawPath(path, RetroInk, alpha = alpha,
        style = Stroke(unit * .008f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawRetroMouth(center: Offset, unit: Float, pose: MouthPose, time: Float, alpha: Float) {
    // Draw both edges from the same contour so even a closed mouth can morph into a gasp.
    val points = 12
    val path = Path()
    fun point(step: Int, edge: Float): Offset {
        val position = step * 2f / points - 1f
        val arch = (1f - position * position).coerceAtLeast(0f)
        val wave = sin(position * 10f + shiverWave(time, 6) * .9f)
        val aperture = kotlin.math.sqrt(arch) * pose.opening / 2f
        val y = arch * pose.bend + position * pose.tilt + wave * pose.tremor + aperture * edge
        return center + Offset(position * pose.width / 2f, y) * unit
    }
    val first = point(0, -1f)
    path.moveTo(first.x, first.y)
    for (step in 1..points) {
        val vertex = point(step, -1f)
        path.lineTo(vertex.x, vertex.y)
    }
    if (pose.opening > .001f) {
        for (step in points - 1 downTo 0) {
            val vertex = point(step, 1f)
            path.lineTo(vertex.x, vertex.y)
        }
        path.close()
        drawPath(path, Color(0xFF255F50), alpha = alpha)
    }
    drawPath(path, RetroInk, alpha = alpha,
        style = Stroke(unit * .010f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
private fun DrawScope.drawOperationGlasses(
    leftEye: Offset,
    rightEye: Offset,
    eyeWidth: Float,
    eyeHeight: Float,
    progress: Float,
    lensOpacity: Float
) {
    val width = min((rightEye.x - leftEye.x) * .68f, eyeWidth * 1.78f)
    val height = min(eyeHeight * .97f, width * .69f)
    val frame = Color(0xFF19212A)
    val stroke = height * .075f
    val lift = (1f - progress) * (maxOf(leftEye.y, rightEye.y) + height)
    val left = leftEye - Offset(0f, lift)
    val right = rightEye - Offset(0f, lift)
    val bridgeY = height * .22f
    drawLine(frame, left + Offset(width * .45f, -bridgeY), right + Offset(-width * .45f, -bridgeY),
        stroke, StrokeCap.Round)
    drawLine(frame, left + Offset(-width * .48f, -bridgeY), left + Offset(-width * .68f, -bridgeY * 1.22f),
        stroke, StrokeCap.Round)
    drawLine(frame, right + Offset(width * .48f, -bridgeY), right + Offset(width * .68f, -bridgeY * 1.22f),
        stroke, StrokeCap.Round)

    for (center in listOf(left, right)) {
        val x = center.x - width / 2
        val y = center.y - height / 2
        val lens = Path().apply {
            moveTo(x + width * .09f, y)
            lineTo(x + width * .91f, y)
            quadraticTo(x + width, y, x + width, y + height * .18f)
            lineTo(x + width * .94f, y + height * .77f)
            quadraticTo(x + width * .91f, y + height, x + width * .73f, y + height)
            lineTo(x + width * .25f, y + height)
            quadraticTo(x + width * .09f, y + height, x + width * .06f, y + height * .80f)
            lineTo(x, y + height * .18f)
            quadraticTo(x, y, x + width * .09f, y)
            close()
        }
        drawPath(lens, Brush.verticalGradient(
            listOf(Color(0xFF263344).copy(alpha = .91f * lensOpacity),
                Color(0xFF0D1620).copy(alpha = .81f * lensOpacity)), y, y + height
        ))
        clipPath(lens) {
            val shine = Color(0xFFBDD9EB).copy(alpha = .24f)
            drawLine(shine, Offset(x + width * .18f, y + height * .69f),
                Offset(x + width * .45f, y + height * .13f), height * .065f, StrokeCap.Round)
            drawLine(shine.copy(alpha = .12f), Offset(x + width * .30f, y + height * .72f),
                Offset(x + width * .54f, y + height * .20f), height * .025f, StrokeCap.Round)
        }
        drawPath(lens, frame, style = Stroke(stroke))
    }
}
internal fun DrawScope.drawMintFaceBackground(alert: Boolean = false) {
    val centerTint = if (alert) Color(0xFFE7BDB5) else RetroScreen
    val edgeTint = if (alert) Color(0xFFD29D9A) else Color(0xFFB0D5A9)
    val radius = maxOf(size.width * .64f, size.height * .76f)
    if (radius <= 0f) return
    drawRect(Brush.radialGradient(listOf(centerTint, edgeTint), center, radius))
    val spacing = maxOf(3.dp.toPx(), minOf(size.width, size.height) * .023f)
    var y = spacing
    while (y < size.height) {
        drawLine(RetroInk.copy(alpha = .038f), Offset(0f, y), Offset(size.width, y))
        y += spacing
    }
}

private fun DrawScope.drawNoveltyGlasses(left: Offset, right: Offset, eyeWidth: Float, eyeHeight: Float) {
    val radius = maxOf(eyeWidth, eyeHeight) * .62f
    val frame = Color(0xFF376C57)
    val thickness = eyeWidth * .065f
    val from = left + Offset(radius * .96f, -radius * .13f)
    val to = right + Offset(-radius * .96f, -radius * .13f)
    val bridge = Path().apply {
        moveTo(from.x, from.y)
        quadraticTo((from.x + to.x) / 2, (from.y + to.y) / 2 - radius * .36f, to.x, to.y)
    }
    drawPath(bridge, frame, style = Stroke(thickness, cap = StrokeCap.Round))
    for ((eye, side) in listOf(left to -1f, right to 1f)) {
        drawLine(frame, eye + Offset(side * radius * .97f, -radius * .22f),
            eye + Offset(side * radius * 1.30f, -radius * .30f), thickness, StrokeCap.Round)
        drawCircle(Color.White.copy(alpha = .12f), radius, eye)
        drawCircle(frame, radius, eye, style = Stroke(thickness))
    }
}
