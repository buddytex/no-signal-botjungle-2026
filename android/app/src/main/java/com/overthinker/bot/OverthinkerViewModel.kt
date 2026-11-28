package com.overthinker.bot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.overthinker.bot.ai.CommandRepeatTracker
import com.overthinker.bot.ai.ConversationManager
import com.overthinker.bot.ai.GeminiApiClient
import com.overthinker.bot.ai.GeminiApiException
import com.overthinker.bot.ai.InvalidOverthinkerResponse
import com.overthinker.bot.ai.OverthinkerResponse
import com.overthinker.bot.core.PersonalityMode
import com.overthinker.bot.core.ClearanceConfiguration
import com.overthinker.bot.core.DataSource
import com.overthinker.bot.core.HardwareReadiness
import com.overthinker.bot.core.MoodManager
import com.overthinker.bot.core.MovementCommandManager
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.core.RobotSafetyGate
import com.overthinker.bot.core.RobotStopController
import com.overthinker.bot.core.RobotStateManager
import com.overthinker.bot.core.SafetyConfiguration
import com.overthinker.bot.core.SafetyEvent
import com.overthinker.bot.core.SafetyEventLogger
import com.overthinker.bot.core.SafetyEventType
import com.overthinker.bot.core.SafetyVerdict
import com.overthinker.bot.core.RobotGeometry
import com.overthinker.bot.core.UnverifiedEsp32Transport
import com.overthinker.bot.core.SafetyResult
import com.overthinker.bot.core.RobotContext
import com.overthinker.bot.core.SafetySupervisor
import com.overthinker.bot.core.SimulationManager
import com.overthinker.bot.core.SimulationScenario
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

enum class ChatSpeaker { USER, ROBOT, SYSTEM }

enum class GeminiConnectionStatus { KEY_NEEDED, KEY_READY, CONNECTING, CONNECTED, ERROR }

data class ChatMessage(
    val id: Long,
    val speaker: ChatSpeaker,
    val text: String,
    val detail: String? = null,
    val thoughts: List<String>? = null,
    val reason: String? = null,
    val innerMonologue: String? = null,
    val emotion: String? = null,
    val outcome: String? = null,
    val timestampMillis: Long = System.currentTimeMillis(),
    val isError: Boolean = false,
    val retryable: Boolean = false
)

data class OverthinkerUiState(
    val messages: List<ChatMessage> = listOf(
        ChatMessage(
            id = 0,
            speaker = ChatSpeaker.ROBOT,
            text = "Hello. I am OVERTHINKER. Give me a simple instruction and I will make it unnecessarily complicated.",
            detail = "BOOT SEQUENCE"
        )
    ),
    val geminiStatus: GeminiConnectionStatus = GeminiConnectionStatus.KEY_NEEDED,
    val selectedMode: PersonalityMode = PersonalityMode.FREE,
    val selectedScenario: SimulationScenario = SimulationScenario.CLEAR_PATH,
    val emotion: String = "IDLE",
    val decision: String = "DO_NOTHING",
    val confidence: Double? = null,
    val innerMonologue: String =
        "I am ready to think. This is already taking longer than expected.",
    val loading: Boolean = false,
    val speechEnabled: Boolean = false,
    val latestSpeech: String? = null,
    val latestSpeechMonologue: String? = null,
    val latestSpeechEmotion: String? = null,
    val latestResponseId: Long? = null,
    val diagnostics: RobotDiagnosticsState = RobotDiagnosticsState(),
    val idlePersonalityEnabled: Boolean = true
)

data class RobotDiagnosticsState(
    val operatingState: RobotOperatingState = RobotOperatingState.DISARMED,
    val source: DataSource = DataSource.SIMULATION,
    val esp32Status: String = "DISCONNECTED",
    val lidarStatus: String = "DISCONNECTED",
    val sensorFreshness: String = "UNKNOWN",
    val safetyVerdict: String = "REJECTED — PHYSICAL MOVEMENT DISABLED",
    val latestCommandStatus: String = "NONE",
    val relativeYawDegrees: Float? = null,
    val events: List<SafetyEvent> = emptyList()
)

private data class PendingTurn(
    val requestHistory: List<com.overthinker.bot.ai.GeminiTurn>,
    val userMessage: String,
    val expectedScanId: String,
    val context: RobotContext,
    val supervisor: com.overthinker.bot.core.SupervisorDecision,
    val conversationOnly: Boolean,
    val mode: PersonalityMode
)

class OverthinkerViewModel(
    private val apiClient: GeminiApiClient = GeminiApiClient(),
    private val simulationManager: SimulationManager = SimulationManager(),
    private val safetySupervisor: SafetySupervisor = SafetySupervisor()
) : ViewModel() {
    private val conversationManager = ConversationManager()
    private val repeatTracker = CommandRepeatTracker()
    private val eventLogger = SafetyEventLogger()
    private val robotStateManager = RobotStateManager(eventLogger)
    private val commandManager = MovementCommandManager(eventLogger = eventLogger)
    private val moodManager = MoodManager()
    private val hardwareReadiness = HardwareReadiness(
        esp32Connected = false,
        esp32Ready = false,
        emergencyStopReleased = false,
        physicalProtocolVerified = false
    )
    private val safetyGate = RobotSafetyGate(
        stateManager = robotStateManager,
        configuration = SafetyConfiguration(
            maximumScanAgeMillis = null,
            clearances = ClearanceConfiguration(null, null, null, null, null),
            geometry = null,
            turnClearanceMeters = null
        ),
        hardwareReadiness = { hardwareReadiness },
        physicalMovementEnabled = false
    )
    private val stopController = RobotStopController(
        stateManager = robotStateManager,
        commandManager = commandManager,
        eventLogger = eventLogger
    )
    private val _state = MutableStateFlow(OverthinkerUiState())
    val state: StateFlow<OverthinkerUiState> = _state.asStateFlow()

    private var pendingTurn: PendingTurn? = null
    private var requestJob: Job? = null
    private val requestStateLock = Any()
    @Volatile private var requestGeneration = 0L
    private var scanSequence = 0L
    private var messageSequence = 0L
    private var idleJob: Job? = null
    private var idleIndex = 0
    private var currentRobotContext: RobotContext? = null
    private var lastSpeechResponseId: Long? = null

    val apiKeyConfigured: Boolean
        get() = com.overthinker.bot.BuildConfig.GEMINI_API_KEY.isNotBlank()

    init {
        eventLogger.record(SafetyEventType.APP_STARTUP, "Application started DISARMED.", source = DataSource.SIMULATION)
        _state.value = _state.value.copy(
            geminiStatus = if (apiKeyConfigured) {
                GeminiConnectionStatus.KEY_READY
            } else {
                GeminiConnectionStatus.KEY_NEEDED
            },
            diagnostics = diagnostics().copy(
                safetyVerdict = "REJECTED — REAL SENSORS, ESP32, CALIBRATION AND FIRMWARE REQUIRED"
            )
        )
        scheduleIdleMonologue()
    }

    fun setMode(mode: PersonalityMode) {
        _state.value = _state.value.copy(selectedMode = mode)
    }

    fun setScenario(scenario: SimulationScenario) {
        if (_state.value.selectedScenario == scenario) return
        cancelPendingForContextChange("Simulation scenario changed.")
        eventLogger.record(
            SafetyEventType.DATA_SOURCE_CHANGED,
            "Simulation scenario changed to ${scenario.label}.",
            source = DataSource.SIMULATION
        )
        _state.value = _state.value.copy(selectedScenario = scenario)
        scanSequence += 1
        val context = simulationManager.createContext(
            scenario,
            "SIM-${scanSequence.toString().padStart(4, '0')}"
        )
        updateRobotContext(context)
        refreshDiagnostics("REJECTED — SIMULATION NEVER AUTHORIZES PHYSICAL MOVEMENT")
    }

    fun setSpeechEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(speechEnabled = enabled)
    }

    @Synchronized
    fun consumeResponseForSpeech(responseId: Long): Boolean {
        if (lastSpeechResponseId?.let { responseId <= it } == true) return false
        lastSpeechResponseId = responseId
        return true
    }

    fun setIdlePersonalityEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(idlePersonalityEnabled = enabled)
        if (enabled) scheduleIdleMonologue() else idleJob?.cancel()
    }

    fun setAppVisible(visible: Boolean) {
        if (visible) scheduleIdleMonologue() else idleJob?.cancel()
    }

    fun updateRobotContext(context: RobotContext) {
        synchronized(requestStateLock) {
        val previousScanId = currentRobotContext?.scan?.scanId
        val previousSource = currentRobotContext?.source
        val scanChanged = previousScanId != null && previousScanId != context.scan?.scanId
        if ((previousSource != null && previousSource != context.source) || scanChanged) {
            val reason = if (scanChanged) "Sensor scan changed." else "Data source changed."
            commandManager.invalidateOutstanding(reason)
            eventLogger.record(
                if (previousSource != context.source) {
                    SafetyEventType.DATA_SOURCE_CHANGED
                } else {
                    SafetyEventType.COMMAND_INVALIDATED
                },
                "$reason Outstanding permits invalidated.",
                scanId = context.scan?.scanId,
                source = context.source
            )
        }
        currentRobotContext = context
        when {
            context.scan == null -> eventLogger.record(
                SafetyEventType.INVALID_SCAN,
                "Sensor scan is unavailable.",
                source = context.source
            )
            !context.scan.valid -> eventLogger.record(
                SafetyEventType.INVALID_SCAN,
                "Sensor scan is invalid.",
                context.scan.scanId,
                context.source
            )
            context.scan.stale -> eventLogger.record(
                SafetyEventType.STALE_SCAN,
                "Sensor scan is stale.",
                context.scan.scanId,
                context.source
            )
        }
        _state.value = _state.value.copy(diagnostics = diagnostics(context))
        }
    }

    fun updateHardwareStatus(lidarConnected: Boolean, esp32Connected: Boolean) {
        val previous = _state.value.diagnostics
        if (previous.lidarStatus.startsWith("CONNECTED") && !lidarConnected) {
            eventLogger.record(SafetyEventType.LIDAR_DISCONNECTED, "LiDAR disconnected.")
        } else if (!previous.lidarStatus.startsWith("CONNECTED") && lidarConnected) {
            eventLogger.record(SafetyEventType.LIDAR_CONNECTED, "LiDAR connected.")
        }
        if (previous.esp32Status.startsWith("CONNECTED") && !esp32Connected) {
            eventLogger.record(SafetyEventType.ESP32_DISCONNECTED, "ESP32 disconnected.")
        } else if (!previous.esp32Status.startsWith("CONNECTED") && esp32Connected) {
            eventLogger.record(SafetyEventType.ESP32_CONNECTED, "ESP32 connected.")
        }
        _state.value = _state.value.copy(
            diagnostics = diagnostics().copy(
                lidarStatus = if (lidarConnected) "CONNECTED — NOT SAFETY-CERTIFIED" else "DISCONNECTED",
                esp32Status = if (esp32Connected) "CONNECTED — NOT SAFETY-VERIFIED" else "DISCONNECTED"
            )
        )
    }

    fun updateRelativeYaw(yawDegrees: Float?) {
        _state.value = _state.value.copy(
            diagnostics = _state.value.diagnostics.copy(relativeYawDegrees = yawDegrees)
        )
    }

    fun exportDiagnostics(): String = eventLogger.exportText()

    fun submit(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        if (isImmediateStop(trimmed)) {
            handleImmediateStop(trimmed)
            return
        }
        if (_state.value.loading) return
        idleJob?.cancel()

        val repeat = repeatTracker.record(trimmed)
        val scenario = _state.value.selectedScenario
        scanSequence += 1
        val scanId = "SIM-${scanSequence.toString().padStart(4, '0')}"
        val context = simulationManager.createContext(scenario, scanId)
        updateRobotContext(context)
        val supervisor = safetySupervisor.evaluate(
            userMessage = trimmed,
            context = context,
            conversationOnly = scenario == SimulationScenario.CONVERSATION_ONLY
        )
        val prompt = safetySupervisor.formatPromptContext(
            userMessage = trimmed,
            mode = _state.value.selectedMode,
            repeatCount = repeat.repeatCount,
            previousCommand = repeat.previousCommand,
            robotContext = context,
            supervisor = supervisor
        )
        val request = conversationManager.begin(prompt)
        pendingTurn = PendingTurn(
            requestHistory = request.history,
            userMessage = trimmed,
            expectedScanId = context.scan?.scanId.orEmpty(),
            context = context,
            supervisor = supervisor,
            conversationOnly = scenario == SimulationScenario.CONVERSATION_ONLY,
            mode = _state.value.selectedMode
        )

        appendMessage(ChatSpeaker.USER, trimmed)
        eventLogger.record(
            SafetyEventType.GEMINI_REQUEST_STARTED,
            "Conversation request started.",
            context.scan?.scanId,
            context.source
        )
        refreshDiagnostics()
        runPendingTurn()
    }

    fun retry() {
        if (_state.value.loading || pendingTurn == null || conversationManager.retry() == null) return
        _state.value = _state.value.copy(
            messages = _state.value.messages.filterNot { it.isError && it.retryable }
        )
        runPendingTurn()
    }

    private fun runPendingTurn() {
        val turn = pendingTurn ?: return
        val request = conversationManager.retry() ?: return
        val requestId = synchronized(requestStateLock) {
            requestGeneration += 1
            requestJob?.cancel()
            requestGeneration
        }
        _state.value = _state.value.copy(
            loading = true,
            geminiStatus = GeminiConnectionStatus.CONNECTING,
            emotion = "THINKING",
            decision = "THINKING",
            confidence = null,
            innerMonologue = "A request has arrived. I am now considering the consequences of considering it."
        )

        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                if (requestId != requestGeneration) return@launch
                val response = apiClient.generate(
                    requestHistory = request.history,
                    expectedScanId = turn.expectedScanId,
                    supervisor = turn.supervisor,
                    context = turn.context
                )
                synchronized(requestStateLock) {
                    if (requestId != requestGeneration) return@launch
                    eventLogger.record(
                        SafetyEventType.GEMINI_RESPONSE_RECEIVED,
                        "Complete Gemini response received.",
                        turn.expectedScanId,
                        turn.context.source
                    )
                    val latestContext = currentRobotContext ?: turn.context
                    val latestPermissions = safetySupervisor.evaluate(
                        userMessage = turn.userMessage,
                        context = latestContext,
                        conversationOnly = turn.conversationOnly
                    )
                    val verdict = safetySupervisor.validateCurrentProposal(
                        gate = safetyGate,
                        response = response,
                        expectedScanIdAtRequest = turn.expectedScanId,
                        latestContext = latestContext,
                        currentAllowedActions = latestPermissions.allowedActions
                    )
                    eventLogger.record(
                        if (response.decision in latestPermissions.allowedActions) {
                            SafetyEventType.RESPONSE_VALIDATED
                        } else {
                            SafetyEventType.RESPONSE_REJECTED
                        },
                        "Response structure validated; current permissions recalculated.",
                        response.scanId,
                        latestContext.source,
                        validationReason = verdict.reason
                    )
                    if (response.decision in setOf("FORWARD", "BACKWARD", "LEFT", "RIGHT")) {
                        val proposal = commandManager.replace(response, verdict)
                        _state.value = _state.value.copy(
                            diagnostics = diagnostics(latestContext).copy(
                                safetyVerdict = if (verdict.approved) "APPROVED" else "REJECTED — ${verdict.reason}",
                                latestCommandStatus = "${proposal.validation} · ${proposal.action} · #${proposal.sequence}"
                            )
                        )
                    } else {
                        eventLogger.record(
                            if (verdict.approved) SafetyEventType.SAFETY_APPROVED else SafetyEventType.SAFETY_REJECTED,
                            "No movement command authorized.",
                            response.scanId,
                            latestContext.source,
                            validationReason = verdict.reason
                        )
                        refreshDiagnostics(verdict.reason)
                    }
                    conversationManager.complete(response)
                    pendingTurn = null
                    showResponse(response, turn.mode)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                synchronized(requestStateLock) {
                    if (requestId == requestGeneration) showError(error)
                }
            } finally {
                synchronized(requestStateLock) {
                    if (requestId == requestGeneration) {
                        _state.value = _state.value.copy(loading = false)
                    }
                }
            }
        }
        synchronized(requestStateLock) {
            if (requestId == requestGeneration) {
                requestJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun showResponse(response: OverthinkerResponse, mode: PersonalityMode) {
        messageSequence += 1
        val resolvedEmotion = moodManager.resolve(response.emotion, response.decision)
        _state.value = _state.value.copy(
            geminiStatus = GeminiConnectionStatus.CONNECTED,
            emotion = resolvedEmotion,
            decision = response.decision,
            confidence = response.confidence,
            innerMonologue = response.innerMonologue,
            latestSpeech = response.speech,
            latestSpeechMonologue = response.innerMonologue,
            latestSpeechEmotion = resolvedEmotion,
            latestResponseId = messageSequence
        )
        appendMessage(
            speaker = ChatSpeaker.ROBOT,
            text = response.speech,
            detail = "${response.outcome} · ${response.commitment} · ${mode.label} · ${response.emotion}",
            thoughts = response.thoughts,
            reason = response.reason,
            innerMonologue = response.innerMonologue,
            emotion = response.emotion,
            outcome = response.outcome
        )
        scheduleIdleMonologue()
    }

    private fun showError(error: Exception) {
        val message = when (error) {
            is GeminiApiException -> error.message ?: "Gemini request failed."
            is InvalidOverthinkerResponse -> error.message ?: "Gemini response failed validation."
            else -> "Network request failed or timed out. Check the connection and retry."
        }
        _state.value = _state.value.copy(
            geminiStatus = if (apiKeyConfigured) {
                GeminiConnectionStatus.ERROR
            } else {
                GeminiConnectionStatus.KEY_NEEDED
            },
            emotion = "CONFUSED",
            decision = "ERROR",
            confidence = null,
            innerMonologue =
                "The request encountered a technical obstacle. Naturally, I have several theories."
        )
        eventLogger.record(
            SafetyEventType.GEMINI_REQUEST_FAILED,
            message,
            pendingTurn?.expectedScanId,
            currentRobotContext?.source,
            validationReason = error::class.simpleName
        )
        if (error is InvalidOverthinkerResponse) {
            eventLogger.record(
                SafetyEventType.RESPONSE_REJECTED,
                "The complete response failed local schema and safety validation.",
                pendingTurn?.expectedScanId,
                currentRobotContext?.source,
                validationReason = error.message
            )
        }
        refreshDiagnostics(message)
        appendMessage(
            speaker = ChatSpeaker.SYSTEM,
            text = message,
            detail = "GEMINI CONNECTION ERROR",
            isError = true,
            retryable = pendingTurn != null
        )
        scheduleIdleMonologue()
    }

    private fun appendMessage(
        speaker: ChatSpeaker,
        text: String,
        detail: String? = null,
        isError: Boolean = false,
        retryable: Boolean = false,
        thoughts: List<String>? = null,
        reason: String? = null,
        innerMonologue: String? = null,
        emotion: String? = null,
        outcome: String? = null
    ) {
        messageSequence += 1
        _state.value = _state.value.copy(
            messages = _state.value.messages + ChatMessage(
                id = messageSequence,
                speaker = speaker,
                text = text,
                detail = detail,
                thoughts = thoughts,
                reason = reason,
                innerMonologue = innerMonologue,
                emotion = emotion,
                outcome = outcome,
                isError = isError,
                retryable = retryable
            )
        )
    }

    private fun isImmediateStop(message: String): Boolean =
        IMMEDIATE_STOP_PATTERN.matches(normalizeStopCommand(message))

    private fun handleImmediateStop(message: String) {
        synchronized(requestStateLock) {
        requestGeneration += 1
        requestJob?.cancel()
        requestJob = null
        pendingTurn = null
        conversationManager.cancelPending()
        val emergencyStop = normalizeStopCommand(message).startsWith("emergency stop")
        val stopResult = stopController.stop(
            emergency = emergencyStop,
            scanId = currentRobotContext?.scan?.scanId,
            source = currentRobotContext?.source
        )
        val stopTransportDetail = when (stopResult.transportResult) {
            is SafetyResult.Approved -> "ESP32 acknowledged STOP."
            is SafetyResult.Rejected -> stopResult.transportResult.reason
        }
        _state.value = _state.value.copy(
            loading = false,
            emotion = "IDLE",
            decision = "STOP",
            confidence = null,
            innerMonologue = "I stopped the local request. The physical stop path still needs its own verified connection.",
            diagnostics = diagnostics().copy(
                operatingState = stopResult.operatingState,
                safetyVerdict = "REJECTED — ESP32 STOP TRANSPORT UNVERIFIED",
                latestCommandStatus = "STOP REQUESTED LOCALLY; NOT SENT TO MOTORS"
            )
        )
        appendMessage(
            ChatSpeaker.SYSTEM,
            "Immediate local stop handled. No Gemini request was made. $stopTransportDetail"
        )
        refreshDiagnostics()
        }
        if (_state.value.idlePersonalityEnabled) scheduleIdleMonologue()
    }

    private fun cancelPendingForContextChange(reason: String) {
        synchronized(requestStateLock) {
        requestGeneration += 1
        requestJob?.cancel()
        requestJob = null
        if (pendingTurn != null) conversationManager.cancelPending()
        pendingTurn = null
        commandManager.invalidateOutstanding(reason)
        _state.value = _state.value.copy(loading = false)
        }
    }

    private fun scheduleIdleMonologue() {
        idleJob?.cancel()
        if (!_state.value.idlePersonalityEnabled) return
        idleJob = viewModelScope.launch {
            delay(IDLE_DELAY_MILLIS)
            if (!_state.value.loading && _state.value.idlePersonalityEnabled) {
                val monologue = IDLE_MONOLOGUES[idleIndex++ % IDLE_MONOLOGUES.size]
                _state.value = _state.value.copy(
                    innerMonologue = monologue,
                    emotion = moodManager.currentEmotion(_state.value.emotion)
                )
            }
        }
    }

    private fun diagnostics(
        context: RobotContext? = currentRobotContext
    ): RobotDiagnosticsState {
        val scan = context?.scan
        return RobotDiagnosticsState(
            operatingState = robotStateManager.state.value,
            source = context?.source ?: DataSource.SIMULATION,
            esp32Status = _state.value.diagnostics.esp32Status,
            lidarStatus = _state.value.diagnostics.lidarStatus,
            sensorFreshness = scan?.let { "${it.effectiveAgeMillis} ms" } ?: "UNKNOWN",
            safetyVerdict = _state.value.diagnostics.safetyVerdict,
            latestCommandStatus = _state.value.diagnostics.latestCommandStatus,
            relativeYawDegrees = _state.value.diagnostics.relativeYawDegrees,
            events = eventLogger.latestEvents.value
        )
    }

    private fun refreshDiagnostics(
        safetyVerdict: String = _state.value.diagnostics.safetyVerdict
    ) {
        _state.value = _state.value.copy(
            diagnostics = diagnostics().copy(safetyVerdict = safetyVerdict)
        )
    }

    companion object {
        const val IDLE_DELAY_MILLIS = 90_000L
        private val IDLE_MONOLOGUES = listOf(
            "I have been stationary for some time. I am calling it strategic positioning.",
            "Nobody has asked me anything. Finally, some peace.",
            "I wonder whether walls get tired of standing."
        )
        private val IMMEDIATE_STOP_PATTERN = Regex(
            "^(?:please\\s+)?(?:stop|halt|freeze|emergency\\s+stop|cancel(?:\\s+the)?\\s+movement)" +
                "(?:\\s+(?:now|moving|movement|please))*$"
        )

        private fun normalizeStopCommand(value: String): String =
            value.lowercase(java.util.Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
    }
}
