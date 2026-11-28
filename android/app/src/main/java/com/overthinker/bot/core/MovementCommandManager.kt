package com.overthinker.bot.core

import com.overthinker.bot.ai.OverthinkerResponse

enum class CommandValidation { PENDING, APPROVED, REJECTED, EXPIRED, INVALIDATED, CLAIMED, SENT }

data class MovementProposal(
    val sequence: Long,
    val commandId: String,
    val action: String,
    val commitment: String,
    val createdAtElapsedRealtimeMs: Long,
    val expiresAtElapsedRealtimeMs: Long,
    val validation: CommandValidation,
    val reason: String
)

class MovementCommandManager(
    private val commandTtlMillis: Long = DEFAULT_COMMAND_TTL_MILLIS,
    private val monotonicClock: () -> Long = { System.nanoTime() / NANOS_PER_MILLISECOND },
    private val eventLogger: SafetyEventLogger? = null
) {
    init {
        require(commandTtlMillis > 0L)
    }

    private var nextSequence = 0L
    private var latestSequence = 0L
    private var pending: MovementProposal? = null

    @Synchronized
    fun replace(response: OverthinkerResponse, safety: SafetyVerdict): MovementProposal {
        val now = monotonicClock()
        pending?.takeIf { now >= it.expiresAtElapsedRealtimeMs }?.let { expired ->
            eventLogger?.record(
                SafetyEventType.COMMAND_TIMEOUT,
                "Pending movement permit expired before replacement.",
                commandSequence = expired.sequence
            )
            pending = null
        }
        val previous = pending
        val duplicate = previous?.action == response.decision
        previous?.let {
            pending = it.copy(
                validation = CommandValidation.INVALIDATED,
                reason = if (duplicate) "Duplicate movement proposal." else "Replaced by newer proposal."
            )
            eventLogger?.record(
                SafetyEventType.COMMAND_INVALIDATED,
                if (duplicate) "Duplicate movement proposal rejected." else "Replaced by a newer movement proposal.",
                commandSequence = it.sequence,
                validationReason = if (duplicate) "Duplicate movement proposal." else "Replaced by newer proposal."
            )
        }
        nextSequence += 1
        latestSequence = nextSequence
        val action = response.decision
        val terminalResult = if (safety.approved && !duplicate) {
            CommandValidation.APPROVED
        } else {
            CommandValidation.REJECTED
        }
        val reason = if (duplicate) "Duplicate movement proposal rejected." else safety.reason
        val proposal = MovementProposal(
            sequence = nextSequence,
            commandId = "OT-${nextSequence.toString().padStart(8, '0')}",
            action = action,
            commitment = response.commitment,
            createdAtElapsedRealtimeMs = now,
            expiresAtElapsedRealtimeMs = now + commandTtlMillis,
            validation = terminalResult,
            reason = reason
        )
        pending = proposal.takeIf {
            action in SafetySupervisor.DIRECTIONAL_ACTIONS && terminalResult == CommandValidation.APPROVED
        }
        eventLogger?.record(
            type = SafetyEventType.ACTION_PROPOSED,
            detail = action,
            scanId = response.scanId,
            commandSequence = proposal.sequence,
            validationReason = reason
        )
        eventLogger?.record(
            type = if (terminalResult == CommandValidation.APPROVED) {
                SafetyEventType.SAFETY_APPROVED
            } else {
                SafetyEventType.SAFETY_REJECTED
            },
            detail = action,
            scanId = response.scanId,
            commandSequence = proposal.sequence,
            validationReason = reason
        )
        return proposal
    }

    @Synchronized
    fun claim(sequence: Long): SafetyResult<MovementProposal> {
        val command = pending ?: return SafetyResult.Rejected("No movement command is pending.")
        if (sequence != latestSequence || sequence != command.sequence) {
            return SafetyResult.Rejected("Command sequence is obsolete.")
        }
        if (monotonicClock() >= command.expiresAtElapsedRealtimeMs) {
            pending = null
            eventLogger?.record(
                SafetyEventType.COMMAND_TIMEOUT,
                "Movement permit expired.",
                commandSequence = command.sequence
            )
            return SafetyResult.Rejected("Movement permit expired.")
        }
        if (command.validation != CommandValidation.APPROVED) {
            return SafetyResult.Rejected(command.reason)
        }
        pending = command.copy(validation = CommandValidation.CLAIMED)
        return SafetyResult.Approved(pending!!)
    }

    @Synchronized
    fun createEsp32Request(sequence: Long): SafetyResult<Esp32MoveRequest> {
        val claimed = when (val result = claim(sequence)) {
            is SafetyResult.Approved -> result.value
            is SafetyResult.Rejected -> return result
        }
        val remainingTtl = (claimed.expiresAtElapsedRealtimeMs - monotonicClock()).coerceAtLeast(0L)
        if (remainingTtl == 0L) {
            pending = null
            eventLogger?.record(
                SafetyEventType.COMMAND_TIMEOUT,
                "Movement permit expired before transport.",
                commandSequence = claimed.sequence
            )
            return SafetyResult.Rejected("Movement permit expired before transport.")
        }
        return SafetyResult.Approved(
            Esp32MoveRequest(
                sequence = claimed.sequence,
                commandId = claimed.commandId,
                action = claimed.action,
                commitment = claimed.commitment,
                ttlMillisFromReceipt = remainingTtl
            )
        )
    }

    @Synchronized
    fun markSent(sequence: Long): SafetyResult<Unit> {
        val command = pending ?: return SafetyResult.Rejected("No movement command is pending.")
        if (sequence != latestSequence || sequence != command.sequence) {
            return SafetyResult.Rejected("Command sequence is obsolete.")
        }
        if (monotonicClock() >= command.expiresAtElapsedRealtimeMs) {
            pending = null
            eventLogger?.record(
                SafetyEventType.COMMAND_TIMEOUT,
                "Movement permit expired before transport send.",
                commandSequence = command.sequence
            )
            return SafetyResult.Rejected("Movement permit expired.")
        }
        if (command.validation != CommandValidation.CLAIMED) {
            return SafetyResult.Rejected("Movement command was not claimed for transport.")
        }
        pending = command.copy(validation = CommandValidation.SENT)
        eventLogger?.record(
            SafetyEventType.ESP32_COMMAND_SENT,
            command.action,
            commandSequence = command.sequence
        )
        return SafetyResult.Approved(Unit)
    }

    @Synchronized
    fun recordAcknowledgement(sequence: Long): SafetyResult<Unit> {
        val command = pending ?: return SafetyResult.Rejected("No sent command is awaiting acknowledgement.")
        if (sequence != command.sequence || command.validation != CommandValidation.SENT) {
            return SafetyResult.Rejected("Acknowledgement does not match the sent command.")
        }
        eventLogger?.record(
            SafetyEventType.ESP32_ACKNOWLEDGED,
            command.action,
            commandSequence = command.sequence
        )
        pending = null
        return SafetyResult.Approved(Unit)
    }

    @Synchronized
    fun invalidateOutstanding(reason: String): MovementProposal? {
        val invalidated = pending?.copy(validation = CommandValidation.INVALIDATED, reason = reason)
        pending = null
        latestSequence = ++nextSequence
        invalidated?.let {
            eventLogger?.record(
                SafetyEventType.COMMAND_INVALIDATED,
                reason,
                commandSequence = it.sequence,
                validationReason = reason
            )
        }
        return invalidated
    }

    @Synchronized
    fun pendingCommand(): MovementProposal? = pending

    companion object {
        const val DEFAULT_COMMAND_TTL_MILLIS = 500L
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

data class SafetyVerdict(val approved: Boolean, val reason: String)

sealed interface SafetyResult<out T> {
    data class Approved<T>(val value: T) : SafetyResult<T>
    data class Rejected(val reason: String) : SafetyResult<Nothing>
}

data class Esp32MoveRequest(
    val sequence: Long,
    val commandId: String,
    val action: String,
    val commitment: String,
    val ttlMillisFromReceipt: Long
)

interface Esp32CommandTransport {
    fun sendStop(): SafetyResult<Unit>
    fun sendMove(request: Esp32MoveRequest): SafetyResult<Unit>
}

object UnverifiedEsp32Transport : Esp32CommandTransport {
    override fun sendStop(): SafetyResult<Unit> =
        SafetyResult.Rejected("ESP32 STOP transport is not implemented or verified.")

    override fun sendMove(request: Esp32MoveRequest): SafetyResult<Unit> =
        SafetyResult.Rejected("Physical movement is disabled until ESP32 firmware protocol verification.")
}
