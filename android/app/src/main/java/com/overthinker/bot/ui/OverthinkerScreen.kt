package com.overthinker.bot.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import com.overthinker.bot.core.PersonalityMode
import com.overthinker.bot.core.SimulationScenario
import com.overthinker.bot.hardware.sensors.PhoneBatteryState
import com.overthinker.bot.OverthinkerUiState
import com.overthinker.bot.OverthinkerViewModel
import com.overthinker.bot.behaviour.PerformanceState
import com.overthinker.bot.blocksConversation
import com.overthinker.bot.speech.SpeechSettingsState
import com.overthinker.bot.speech.SpeechStatus
import com.overthinker.bot.hardware.esp32.BenchAction
import com.overthinker.bot.hardware.esp32.BenchParameters
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.hardware.esp32.BenchUiState
import com.overthinker.bot.core.SafetyEventType
import kotlinx.coroutines.delay

@Composable
internal fun OverthinkerScreen(
    state: OverthinkerUiState,
    performance: PerformanceState,
    speechStatus: SpeechStatus,
    speechSettings: SpeechSettingsState,
    phoneBattery: PhoneBatteryState,
    bench: BenchUiState,
    onConnectBench: (String, String) -> Unit,
    onForgetBench: () -> Unit,
    onStartBench: (BenchAction, BenchParameters) -> Boolean,
    onCancelBench: () -> Unit,
    onSubmit: (String, Boolean) -> Boolean,
    onRetry: () -> Unit,
    onModeSelected: (PersonalityMode) -> Unit,
    onScenarioSelected: (SimulationScenario) -> Unit,
    onSpeechEnabledChanged: (Boolean) -> Unit,
    onSpeechPitchChanged: (Float) -> Unit,
    onSpeechRateChanged: (Float) -> Unit,
    onSpeechVoiceSelected: (String) -> Unit,
    onTestVoice: () -> Unit,
    onRestoreSpeechDefaults: () -> Unit,
    onIdlePersonalityChanged: (Boolean) -> Unit,
    onBatteryWarningThresholdChanged: (Int) -> Unit,
    onTestBothVoices: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onFaceVisibilityChanged: (Boolean) -> Unit,
    onTheaterSpeech: (String) -> Unit,
    onCancelTheaterSpeech: () -> Unit
) {
    var noveltyGlasses by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf(CompanionPage.FACE) }
    var sleepSeconds by rememberSaveable { mutableIntStateOf(60) }
    var reaction by rememberSaveable { mutableStateOf<FaceExpression?>(null) }
    var reactionId by rememberSaveable { mutableIntStateOf(0) }
    var wink by rememberSaveable { mutableIntStateOf(0) }
    var sleeping by rememberSaveable { mutableStateOf(false) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val showingFace = page == CompanionPage.FACE
    val talking = speechSettings.isSpeaking
    var threat by remember { mutableStateOf<FictionalThreat?>(null) }
    var operationPose by remember { mutableStateOf<FaceExpression?>(null) }
    val radarEyeOpening = remember { Animatable(1f) }
    var stage by remember { mutableStateOf<OperationStage?>(null) }
    var beat by remember { mutableStateOf<FaceExpression?>(null) }
    var beats by remember { mutableStateOf(emptyList<ExpressionBeat>()) }
    var sequenceId by remember { mutableIntStateOf(0) }
    var pendingBenchAction by remember { mutableStateOf<BenchAction?>(null) }
    var wallDemoArmed by remember { mutableStateOf(false) }
    var wallDemoTurn by remember { mutableStateOf<Long?>(null) }
    val benchMoving = bench.running
    var preview by remember { mutableStateOf<FaceExpression?>(null) }
    val safetyPose = OverthinkerExpressionEngine.safetyState(state.diagnostics)
    val lastSafetyEvent = state.diagnostics.events.firstOrNull {
        OverthinkerExpressionEngine.safetyEvent(it) != null
    }
    var observedSafetyEvent by remember { mutableStateOf(lastSafetyEvent) }
    val freshSafetyEvent = lastSafetyEvent != null && lastSafetyEvent != observedSafetyEvent
    val safetyAlertEvent = freshSafetyEvent &&
        !(bench.panicDemo && lastSafetyEvent?.type == SafetyEventType.STOP_REQUESTED)
    val audioReady by rememberUpdatedState(state.speechEnabled && speechStatus == SpeechStatus.READY &&
        !speechSettings.isPlaybackBusy && !performance.active)

    fun react(next: FaceExpression) {
        sleeping = false
        reaction = next
        reactionId++
    }

    fun open(destination: CompanionPage) {
        sleeping = false
        if (destination != CompanionPage.FACE) {
            wallDemoArmed = false
            wallDemoTurn = null
            if (benchMoving) onCancelBench()
        }
        page = destination
    }

    fun abortOperation() {
        threat = null
        operationPose = null
        stage = null
        beat = null
        beats = emptyList()
        sequenceId++
        onCancelTheaterSpeech()
    }

    fun play(animation: List<ExpressionBeat>) {
        beat = animation.firstOrNull()?.expression
        beats = animation
        sequenceId++
    }

    fun startOperation(fiction: FictionalThreat) {
        if (safetyPose != null || freshSafetyEvent || performance.active || threat != null || bench.blocksConversation) return
        preview = null
        sleeping = false
        reaction = null
        threat = fiction
        open(CompanionPage.FACE)
    }

    val listening = rememberFoodListening(
        foreground = resumed && page in setOf(CompanionPage.FACE, CompanionPage.CHAT),
        paused = performance.active || speechSettings.isPlaybackBusy || threat != null ||
            bench.blocksConversation || pendingBenchAction != null || safetyPose != null,
        onTranscript = { transcript, stopListening ->
            if (onSubmit(transcript, wallDemoArmed)) {
                abortOperation()
                preview = null
                if (OverthinkerViewModel.isImmediateStop(transcript)) {
                    wallDemoArmed = false
                    wallDemoTurn = null
                    stopListening()
                }
            }
        }
    )

    fun submit(message: String) {
        if (onSubmit(message, wallDemoArmed)) {
            abortOperation()
            preview = null
            if (OverthinkerViewModel.isImmediateStop(message)) {
                wallDemoArmed = false
                wallDemoTurn = null
                listening.stop()
            }
        }
    }

    fun stop() {
        listening.stop()
        pendingBenchAction = null
        submit("Stop")
        if (!bench.panicDemo) react(FaceExpression.ALERT)
    }

    BackHandler(!showingFace || threat != null || preview != null) {
        when {
            threat != null -> abortOperation()
            preview != null -> preview = null
            else -> open(CompanionPage.FACE)
        }
    }
    LaunchedEffect(showingFace, resumed) { if (resumed) onFaceVisibilityChanged(showingFace) }
    LaunchedEffect(reactionId) {
        if (reaction != null) {
            delay(1_050)
            reaction = null
        }
    }
    LaunchedEffect(sequenceId) {
        for (step in beats) {
            beat = step.expression
            delay(step.durationMillis)
        }
        beat = null
    }
    LaunchedEffect(safetyPose, lastSafetyEvent) {
        observedSafetyEvent = lastSafetyEvent
        if (safetyPose != null || safetyAlertEvent) {
            onCancelBench()
            abortOperation()
            preview = null
            react(FaceExpression.ALERT)
        }
    }
    LaunchedEffect(resumed, showingFace) {
        if (!resumed || !showingFace) {
            if (threat != null) abortOperation() else onCancelTheaterSpeech()
            preview = null
        }
    }
    LaunchedEffect(threat, resumed, safetyPose) {
        val fiction = threat ?: return@LaunchedEffect
        radarEyeOpening.snapTo(1f)
        if (!resumed || safetyPose != null) return@LaunchedEffect
        for (step in OverthinkerExpressionEngine.catastrophe) {
            if (threat !== fiction) return@LaunchedEffect
            stage = null
            operationPose = step.expression
            delay(step.durationMillis)
        }
        operationPose = null
        val blockedDemo = state.selectedScenario == SimulationScenario.OBSTACLE_AHEAD ||
            state.selectedScenario == SimulationScenario.OBSTACLE_BEHIND
        for (step in OperationStage.entries) {
            if (threat !== fiction) return@LaunchedEffect
            if (step == OperationStage.SUMMARY && blockedDemo) {
                for (failure in OverthinkerExpressionEngine.wall.dropLast(1)) {
                    if (threat !== fiction) return@LaunchedEffect
                    operationPose = failure.expression
                    delay(failure.durationMillis)
                }
                operationPose = FaceExpression.MISSION_FAILURE
            }
            if (threat !== fiction) return@LaunchedEffect
            stage = step
            if (step == OperationStage.RECOVERY) operationPose = null
            if (audioReady && step in setOf(OperationStage.IDENTIFY, OperationStage.ROUTE, OperationStage.SUMMARY)) {
                onTheaterSpeech(when {
                    step == OperationStage.IDENTIFY -> "${fiction.briefing} ${step.caption}"
                    step == OperationStage.SUMMARY && blockedDemo -> "The mission failed. I suspect the wall is working with the potatoes."
                    else -> step.caption
                })
            }
            when (step) {
                OperationStage.RADAR_CLOSING -> radarEyeOpening.animateTo(0f, tween(step.durationMillis.toInt()))
                OperationStage.RADAR_OPENING -> radarEyeOpening.animateTo(1f, tween(step.durationMillis.toInt()))
                else -> delay(step.durationMillis)
            }
        }
        stage = null
        threat = null
    }
    LaunchedEffect(showingFace, resumed, sleepSeconds, performance.active, talking, reactionId, wink, threat, preview) {
        sleeping = false
        if (showingFace && resumed && sleepSeconds > 0 && !performance.active && !talking && threat == null && preview == null) {
            delay(sleepSeconds * 1000L)
            sleeping = true
        }
    }

    LaunchedEffect(wallDemoArmed) {
        if (wallDemoArmed) {
            delay(60_000)
            wallDemoArmed = false
            wallDemoTurn = null
        }
    }
    LaunchedEffect(resumed, bench.connected, bench.phase, safetyPose, freshSafetyEvent,
        performance.id, performance.active, performance.completed, wallDemoArmed) {
        if (!wallDemoArmed) return@LaunchedEffect
        if (!resumed || !bench.connected || benchMoving || bench.phase == BenchPhase.STOPPING ||
            safetyPose != null || freshSafetyEvent
        ) {
            wallDemoArmed = false
            wallDemoTurn = null
        } else if (performance.active && performance.wallDemoRequested && wallDemoTurn == null) {
            wallDemoTurn = performance.id
        } else if (!performance.active && wallDemoTurn != null) {
            val start = performance.completed && performance.id == wallDemoTurn
            wallDemoArmed = false
            wallDemoTurn = null
            if (start) onStartBench(BenchAction.WALL_DEMO, BenchParameters())
        }
    }

    pendingBenchAction?.let { action ->
        ConfirmBenchDemo(
            action,
            ready = bench.connected && bench.telemetry?.ready == true && !benchMoving &&
                !performance.active && bench.phase != BenchPhase.STOPPING && safetyPose == null && !freshSafetyEvent &&
                (action != BenchAction.WALL_DEMO || bench.telemetry?.wallDemoReady == true),
            onDismiss = { pendingBenchAction = null },
            onStart = { parameters ->
                if (action == BenchAction.WALL_DEMO || onStartBench(action, parameters)) {
                    if (action == BenchAction.WALL_DEMO) {
                        wallDemoTurn = null
                        wallDemoArmed = true
                    }
                    abortOperation()
                    preview = null
                    reaction = null
                    open(CompanionPage.FACE)
                    pendingBenchAction = null
                }
            }
        )
    }

    val wallPose = when {
        bench.phase == BenchPhase.STARTING && performance.wallDemoRequested && performance.completed ->
            FaceExpression.SUSPICIOUS
        bench.phase == BenchPhase.WALL_RUNNING || bench.phase == BenchPhase.RECOVERING ->
            OverthinkerExpressionEngine.wallFace(bench.telemetry?.autoPhase)
        else -> null
    }
    val expression = OverthinkerExpressionEngine.priorityFace(
        safetyAlert = safetyAlertEvent || safetyPose != null || reaction == FaceExpression.ALERT,
        phase = bench.phase,
        panicDemo = bench.panicDemo,
        performance = wallPose ?: performance.expression
    ) ?: operationPose ?: stage?.expression ?: beat ?: preview ?: reaction
        ?: when {
            state.loading -> FaceExpression.OVERTHINKING
            sleeping -> FaceExpression.SLEEPING
            talking && !benchMoving -> FaceExpression.SPEAKING
            performance.topic != null -> FaceExpression.IDLE
            else -> FaceExpression.fromEmotion(state.emotion)
        }
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF090E21)) {
        if (showingFace) {
            val visibleThreat = threat.takeUnless { expression == FaceExpression.ALERT || bench.panicDemo || performance.active }
            val visibleStage = stage.takeIf { visibleThreat != null }
            val radarActive = visibleStage == OperationStage.ANALYSE
            val radarTransition = visibleStage == OperationStage.RADAR_CLOSING ||
                visibleStage == OperationStage.RADAR_OPENING
            val faceText = Color(0xFF193431)
            val faceDetail = Color(0xFF24453E)
            val faceStop = Color(0xFF682E28)
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                if (resumed && radarActive) {
                    ThreatRadarScanner(Modifier.fillMaxSize())
                } else if (resumed) {
                    RobotFace(
                        requestedExpression = expression,
                        operationActive = visibleThreat != null,
                        radarEyeOpening = {
                            if (radarTransition) radarEyeOpening.value else 1f
                        },
                        radarTransition = radarTransition,
                        glassesInitiallyLanded = (visibleStage?.ordinal ?: -1) > OperationStage.ANALYSE.ordinal,
                        noveltyGlasses = noveltyGlasses,
                        wink = if (!performance.active && reaction == FaceExpression.CURIOUS) wink else 0,
                        modifier = Modifier.fillMaxSize()
                            .semantics {
                                contentDescription = "OVERTHINKER, ${expression.name.lowercase()}"
                                customActions = listOf(
                                    CustomAccessibilityAction("Get OVERTHINKER's attention") {
                                        react(FaceExpression.LISTENING)
                                        true
                                    }
                                )
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = { if (sleeping) react(FaceExpression.LISTENING) },
                                    onTap = { point ->
                                        when (point.x / size.width) {
                                            in 0.18f..0.48f -> {
                                                react(FaceExpression.CURIOUS)
                                                wink++
                                            }
                                            in 0.52f..0.82f -> react(FaceExpression.SUSPICIOUS)
                                            else -> react(FaceExpression.LISTENING)
                                        }
                                    },
                                    onDoubleTap = { react(FaceExpression.SURPRISED) },
                                    onLongPress = { react(FaceExpression.MISCHIEVOUS) }
                                )
                            }
                            .pointerInput(Unit) {
                                var distance = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { distance = 0f },
                                    onDragEnd = {
                                        if (distance < -48.dp.toPx()) open(CompanionPage.CHAT)
                                    }
                                ) { change, amount ->
                                    change.consume()
                                    distance += amount
                                }
                            }
                    )
                }
                Column(Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 12.dp)) {
                    Text("OVERTHINKER", color = faceText, fontSize = 12.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text(
                        when {
                            benchMoving && bench.telemetry?.activeCommand == "WALL_DEMO" ->
                                "Wall demo · ${bench.telemetry?.autoPhase?.replace('_', ' ')}"
                            benchMoving -> "Bench demo · ${bench.telemetry?.completedCycles ?: 0} cycles complete"
                            performance.simulatedWall -> "Simulated wall inspection"
                            wallDemoArmed -> "Wall demo armed · say a food topic"
                            listening.enabled -> listening.status.label
                            talking -> "Speaking"
                            state.loading -> "Overthinking…"
                            sleeping -> "Sleeping"
                            else -> "Artificial Intelligence. Natural Indecision."
                        }, color = faceDetail, fontSize = 10.sp
                    )
                }
                visibleThreat?.let { fiction ->
                    MissionOverlay(
                        fiction, visibleStage, operationPose == FaceExpression.MISSION_FAILURE,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp),
                        onAbort = ::abortOperation
                    )
                }
                Row(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp)) {
                    if (preview != null) {
                        TextButton(onClick = { preview = null }) { Text("End preview", color = faceText) }
                    } else if (threat == null) {
                        TextButton(onClick = { startOperation(OverthinkerExpressionEngine.demoThreat) },
                            enabled = safetyPose == null && !performance.active) { Text("Operation demo", color = faceText) }
                    }
                    if (wallDemoArmed) {
                        TextButton(onClick = {
                            wallDemoArmed = false
                            wallDemoTurn = null
                        }) { Text("Disarm wall demo", color = faceText) }
                    }
                    if (!benchMoving) {
                        TextButton(onClick = { pendingBenchAction = BenchAction.PANIC_SHIVER }, enabled = !performance.active) {
                            Text("PANIC DEMO", color = faceText)
                        }
                    } else {
                        TextButton(onClick = onCancelBench) { Text("Cancel demo", color = faceText) }
                    }
                    TextButton(onClick = listening.toggle) {
                        Text(if (listening.enabled) "Stop listening" else "Food listening", color = faceText)
                    }
                    TextButton(onClick = { open(CompanionPage.CHAT) }) { Text("Chat", color = faceText) }
                    TextButton(onClick = { open(CompanionPage.CONTROLS) }) { Text("Controls", color = faceText) }
                    TextButton(onClick = ::stop) { Text("STOP", color = faceStop) }
                }
            }
        } else {
            val scroll = rememberScrollState()
            LaunchedEffect(page, state.messages.size, state.loading, scroll.maxValue) {
                if (page == CompanionPage.CHAT && scroll.maxValue != Int.MAX_VALUE) {
                    scroll.scrollTo(scroll.maxValue)
                }
            }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { open(CompanionPage.FACE) }) { Text("Face") }
                        TextButton(onClick = { open(CompanionPage.CHAT) },
                            enabled = page != CompanionPage.CHAT) { Text("Chat") }
                        TextButton(onClick = { open(CompanionPage.CONTROLS) },
                            enabled = page != CompanionPage.CONTROLS) { Text("Controls") }
                        TextButton(onClick = { open(CompanionPage.DIAGNOSTICS) },
                            enabled = page != CompanionPage.DIAGNOSTICS) { Text("Diagnostics") }
                    }
                    TextButton(onClick = ::stop) { Text("STOP", color = Amber) }
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val showPreview = page != CompanionPage.CONTROLS && resumed &&
                        maxWidth >= 520.dp && maxHeight >= 150.dp
                    Row(Modifier.fillMaxSize()) {
                        if (showPreview) {
                            RobotFace(
                                requestedExpression = expression,
                                noveltyGlasses = noveltyGlasses,
                                wink = 0,
                                modifier = Modifier.weight(.58f).fillMaxHeight()
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(
                            Modifier.weight(1f).fillMaxHeight().verticalScroll(scroll).padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            when (page) {
                                CompanionPage.FACE -> Unit
                                CompanionPage.CHAT -> {
                                    OverthinkerHeader(state.geminiStatus)
                                    QuickCommands { command ->
                                        if (command == "Stop") stop() else input = command
                                    }
                                    ConversationPanel(state.messages, state.loading, onRetry)
                                }
                                CompanionPage.CONTROLS -> {
                                    PersonalitySelector(state.selectedMode, onModeSelected)
                                    SpeechSettingsPanel(
                                        enabled = state.speechEnabled,
                                        status = speechStatus,
                                        settings = speechSettings,
                                        onEnabledChanged = onSpeechEnabledChanged,
                                        onPitchChanged = onSpeechPitchChanged,
                                        onRateChanged = onSpeechRateChanged,
                                        onVoiceSelected = onSpeechVoiceSelected,
                                        onTestVoice = onTestVoice,
                                        onRestoreDefaults = onRestoreSpeechDefaults
                                    )
                                    FilterChip(
                                        selected = noveltyGlasses,
                                        onClick = { noveltyGlasses = !noveltyGlasses },
                                        label = { Text("Novelty glasses") }
                                    )
                                    Text("Expression preview", color = White)
                                    Row(
                                        Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FaceExpression.entries.forEach { pose ->
                                            TextButton(onClick = {
                                                open(CompanionPage.FACE)
                                                preview = pose
                                            }) { Text(pose.name.replace('_', ' ')) }
                                        }
                                    }
                                    TextButton(onClick = {
                                        open(CompanionPage.FACE)
                                        play(OverthinkerExpressionEngine.wall)
                                    }) { Text("Simulated wall reaction") }
                                    Text("Face sleeps after", color = White)
                                    Row(
                                        Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(0, 30, 60, 120).forEach { seconds ->
                                            FilterChip(
                                                selected = sleepSeconds == seconds,
                                                onClick = { sleepSeconds = seconds },
                                                label = { Text(if (seconds == 0) "Never" else "${seconds}s") }
                                            )
                                        }
                                    }
                                }
                                CompanionPage.DIAGNOSTICS -> {
                                    SectionLabel("FOOD PERFORMANCE", performance.phase.name.replace('_', ' '))
                                    Text(
                                        listOfNotNull(
                                            listening.status.label,
                                            performance.topic?.let { "${it.name} · ${it.category.name.lowercase()}" },
                                            "Gemini ${state.geminiStatus.name.lowercase().replace('_', ' ')}",
                                            expression.name.replace('_', ' '),
                                            performance.reaction?.name?.replace('_', ' '),
                                            "Wall ${if (performance.simulatedWall) "simulated" else "inactive"}",
                                            "Verified performance capability · stationary"
                                        ).joinToString(" · "), color = White
                                    )
                                    RobotBenchPanel(bench, onConnectBench, onForgetBench)
                                    if (bench.connected && bench.telemetry?.ready == true) {
                                        Text("Wheels-lifted movement checks", color = White)
                                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                                            BenchAction.entries.filter {
                                                it !in setOf(BenchAction.HEARTBEAT, BenchAction.CANCEL, BenchAction.STOP, BenchAction.WALL_DEMO)
                                            }.forEach { action ->
                                                TextButton(onClick = { pendingBenchAction = action }) {
                                                    Text(action.name.replace('_', ' '))
                                                }
                                            }
                                        }
                                    }
                                    TextButton(
                                        onClick = { pendingBenchAction = BenchAction.WALL_DEMO },
                                        enabled = bench.connected && bench.telemetry?.wallDemoReady == true && !performance.active
                                    ) { Text("Arm food-triggered wall demo") }
                                    StatusStrip(state.emotion, state.decision, state.confidence)
                                    InnerMonologuePanel(state.innerMonologue)
                                    SimulationPanel(state.selectedScenario) { scenario ->
                                        onScenarioSelected(scenario)
                                        if (scenario != state.selectedScenario) {
                                            react(when (scenario) {
                                                SimulationScenario.CLEAR_PATH -> FaceExpression.RELIEVED
                                                SimulationScenario.OBSTACLE_AHEAD,
                                                SimulationScenario.OBSTACLE_BEHIND -> FaceExpression.ANXIOUS
                                                SimulationScenario.STALE_SCAN,
                                                SimulationScenario.INVALID_SCAN -> FaceExpression.GLITCHED
                                                SimulationScenario.NO_SENSOR_DATA -> FaceExpression.CONFUSED
                                                SimulationScenario.CONVERSATION_ONLY -> FaceExpression.LISTENING
                                            })
                                        }
                                    }
                                    EngineeringStatusPanel(
                                        diagnostics = state.diagnostics,
                                        emotion = performance.emotion?.name ?: state.emotion,
                                        expression = expression,
                                        performance = performance,
                                        bench = bench,
                                        speechSpeaking = speechSettings.isSpeaking,
                                        phoneBattery = phoneBattery,
                                        idlePersonalityEnabled = state.idlePersonalityEnabled,
                                        relativeYawDegrees = state.diagnostics.relativeYawDegrees,
                                        onIdlePersonalityChanged = onIdlePersonalityChanged,
                                        onBatteryWarningThresholdChanged = onBatteryWarningThresholdChanged,
                                        onTestBothVoices = onTestBothVoices,
                                        onExportDiagnostics = onExportDiagnostics
                                    )
                                }
                            }
                        }
                    }
                }
                if (page == CompanionPage.CHAT) {
                    Text(listening.status.label, color = Muted, fontSize = 11.sp)
                    MessageComposer(
                        onVoice = listening.toggle,
                        listening = listening.enabled,
                        value = input,
                        onValueChange = { input = it },
                        onSend = {
                            if (input.isNotBlank()) {
                                submit(input)
                                input = ""
                            }
                        }
                    )
                }
                Text(
                    "AUTONOMOUS CONTROL · SIMULATION ONLY",
                    color = Amber, fontSize = 9.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun MissionOverlay(
    threat: FictionalThreat,
    stage: OperationStage?,
    missionFailed: Boolean,
    modifier: Modifier = Modifier,
    onAbort: () -> Unit
) {
    Column(modifier.width(226.dp).clip(RoundedCornerShape(14.dp))
        .background(Ink.copy(alpha = .94f)).border(1.dp, Amber.copy(alpha = .36f), RoundedCornerShape(14.dp))
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text("FICTIONAL OPERATION", color = Amber, fontSize = 9.sp, letterSpacing = 1.sp)
        Text(threat.title, color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        val complete = (stage?.ordinal ?: -1) + 1
        Text("Apocalyptic threat level · simulated", color = Amber, fontSize = 9.sp)
        Text(if (stage == null) "Preparing briefing" else "${complete}/${OperationStage.entries.size} · ${stage.task}",
            color = White, fontSize = 10.sp)
        val progress by animateFloatAsState(complete.toFloat() / OperationStage.entries.size, label = "mission progress")
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            color = Amber
        )
        Text(
            if (missionFailed) "Mission failed. The simulated wall remains uncooperative."
            else stage?.caption ?: threat.briefing,
            color = Muted, fontSize = 10.sp
        )
        TextButton(onClick = onAbort) { Text("End demo", color = Amber) }
    }
}

private enum class CompanionPage { FACE, CHAT, CONTROLS, DIAGNOSTICS }
@Composable
private fun MessageComposer(
    value: String,
    onValueChange: (String) -> Unit,
    listening: Boolean,
    onVoice: () -> Unit,
    onSend: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(PanelRaised)
            .border(1.dp, Line, RoundedCornerShape(18.dp))
            .padding(start = 14.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            textStyle = TextStyle(color = White, fontSize = 14.sp, lineHeight = 19.sp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { innerTextField ->
                Box {
                    if (value.isEmpty()) {
                        Text("Mention a food…", color = Muted, fontSize = 13.sp)
                    }
                    innerTextField()
                }
            }
        )
        TextButton(onClick = onVoice) { Text(if (listening) "Stop listening" else "Food listening") }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier.size(42.dp).clip(CircleShape)
                .background(Cyan).clickable(onClick = onSend),
            contentAlignment = Alignment.Center
        ) {
            Text("↑", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}
