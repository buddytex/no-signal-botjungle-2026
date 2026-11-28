package com.overthinker.bot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.overthinker.bot.ChatMessage
import com.overthinker.bot.ChatSpeaker
import com.overthinker.bot.GeminiConnectionStatus
import com.overthinker.bot.core.PersonalityMode
import com.overthinker.bot.core.SimulationScenario
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OverthinkerHeader(status: GeminiConnectionStatus) {
    val statusColor = when (status) {
        GeminiConnectionStatus.KEY_NEEDED, GeminiConnectionStatus.ERROR -> Amber
        GeminiConnectionStatus.KEY_READY, GeminiConnectionStatus.CONNECTING -> Cyan
        GeminiConnectionStatus.CONNECTED -> Green
    }
    val statusLabel = when (status) {
        GeminiConnectionStatus.KEY_NEEDED -> "KEY NEEDED"
        GeminiConnectionStatus.KEY_READY -> "KEY READY"
        GeminiConnectionStatus.CONNECTING -> "CONNECTING"
        GeminiConnectionStatus.CONNECTED -> "AI ONLINE"
        GeminiConnectionStatus.ERROR -> "API ERROR"
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                "OVERTHINKER",
                color = White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 2.2.sp
            )
            Text(
                "ARTIFICIAL INTELLIGENCE. NATURAL INDECISION.",
                color = Muted,
                fontSize = 8.sp,
                letterSpacing = 1.05.sp
            )
            Text(
                "GEMINI 3.5 FLASH-LITE · AI STUDIO API",
                color = Cyan.copy(alpha = .8f),
                fontSize = 7.sp,
                letterSpacing = .8.sp
            )
        }
        Row(
            modifier = Modifier.clip(CircleShape)
                .background(statusColor.copy(alpha = 0.12f))
                .border(1.dp, statusColor.copy(alpha = 0.35f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(6.dp).background(statusColor, CircleShape))
            Spacer(Modifier.size(6.dp))
            Text(
                statusLabel,
                color = statusColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = .5.sp
            )
        }
    }
}

@Composable
fun StatusStrip(emotion: String, decision: String, confidence: Double?) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        MetricCard("EMOTION", emotion, Modifier.weight(1f), Cyan)
        MetricCard("PROPOSAL", decision, Modifier.weight(1.15f), Amber)
        MetricCard(
            "CONFIDENCE",
            confidence?.let { "${(it * 100).toInt()}%" } ?: "—",
            Modifier.weight(.8f),
            Green
        )
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier, accent: androidx.compose.ui.graphics.Color) {
    Column(
        modifier = modifier.clip(RoundedCornerShape(14.dp))
            .background(Panel)
            .border(1.dp, Line, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 11.dp)
    ) {
        Text(label, color = Muted, fontSize = 8.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(5.dp))
        Text(value, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
fun InnerMonologuePanel(text: String) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(17.dp))
            .background(Panel)
            .border(1.dp, Cyan.copy(alpha = 0.32f), RoundedCornerShape(17.dp))
            .padding(15.dp)
    ) {
        SectionLabel("INNER MONOLOGUE", "PRIVATE · ON SCREEN ONLY")
        Spacer(Modifier.height(9.dp))
        Text("“$text”", color = White, fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun SimulationPanel(selected: SimulationScenario, onSelect: (SimulationScenario) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
            .background(Panel)
            .border(1.dp, Line, RoundedCornerShape(17.dp))
            .padding(14.dp)
    ) {
        SectionLabel("SIMULATION SCENARIO", "MOCK DATA ONLY")
        Spacer(Modifier.height(9.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            SimulationScenario.entries.forEach { scenario ->
                FilterChip(
                    selected = selected == scenario,
                    onClick = { onSelect(scenario) },
                    label = { Text(scenario.label, fontSize = 9.sp, maxLines = 1) }
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "SIMULATION MODE — NO HARDWARE CONNECTED",
            color = Amber,
            fontSize = 8.sp,
            letterSpacing = .65.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun PersonalitySelector(selected: PersonalityMode, onSelect: (PersonalityMode) -> Unit) {
    Column {
        SectionLabel("PERSONALITY MODE", "INCLUDED WITH EACH REQUEST")
        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            PersonalityMode.entries.forEach { mode ->
                FilterChip(
                    selected = selected == mode,
                    onClick = { onSelect(mode) },
                    label = { Text(mode.label, fontSize = 9.sp, letterSpacing = .3.sp, maxLines = 1) }
                )
            }
        }
    }
}

@Composable
fun QuickCommands(onSelect: (String) -> Unit) {
    Column {
        SectionLabel("QUICK TEST COMMANDS", "AI ONLY · NO MOTOR CONTROL")
        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                "Move forward",
                "Move backward",
                "Turn left",
                "Turn right",
                "Stop",
                "Are you conscious?",
                "Why are you thinking so much?",
                "Tell me a joke"
            ).forEach { command ->
                Text(
                    command,
                    color = Muted,
                    fontSize = 10.sp,
                    modifier = Modifier.clip(CircleShape)
                        .background(Panel)
                        .border(1.dp, Line, CircleShape)
                        .clickable { onSelect(command) }
                        .padding(horizontal = 11.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
fun ConversationPanel(
    messages: List<ChatMessage>,
    loading: Boolean,
    onRetry: () -> Unit
) {
    val latestResponseId = messages.lastOrNull {
        it.speaker == ChatSpeaker.ROBOT && it.hasOverthinkingDetails()
    }?.id
    Column {
        SectionLabel("CONVERSATION", if (loading) "THINKING..." else "SESSION HISTORY")
        Spacer(Modifier.height(9.dp))
        messages.forEach { message ->
            ChatBubble(message, onRetry, isLatestResponse = message.id == latestResponseId)
            Spacer(Modifier.height(8.dp))
        }
        if (loading) {
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                    .background(PanelRaised).padding(13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Cyan,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    "Thinking through the obvious. Again.",
                    color = Cyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessage, onRetry: () -> Unit, isLatestResponse: Boolean) {
    val isUser = message.speaker == ChatSpeaker.USER
    val hasOverthinkingDetails = message.hasOverthinkingDetails()
    var detailsExpanded by rememberSaveable(message.id, isLatestResponse) {
        mutableStateOf(isLatestResponse)
    }
    val accent = when {
        message.isError -> Amber
        isUser -> Cyan
        else -> Muted
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(.90f).clip(RoundedCornerShape(16.dp))
                .background(if (isUser) androidx.compose.ui.graphics.Color(0xFF18333A) else PanelRaised)
                .border(1.dp, accent.copy(alpha = if (message.isError) .32f else .20f), RoundedCornerShape(16.dp))
                .padding(12.dp)
        ) {
            Text(
                when (message.speaker) {
                    ChatSpeaker.USER -> "YOU"
                    ChatSpeaker.ROBOT -> "OVERTHINKER"
                    ChatSpeaker.SYSTEM -> "SYSTEM"
                },
                color = accent,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Spacer(Modifier.height(5.dp))
            Text(
                message.text,
                color = White,
                fontSize = if (message.speaker == ChatSpeaker.ROBOT) 14.sp else 13.sp,
                lineHeight = 20.sp,
                fontWeight = if (message.speaker == ChatSpeaker.ROBOT) FontWeight.Medium else FontWeight.Normal
            )
            message.detail?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = Muted, fontSize = 8.sp, letterSpacing = .65.sp)
            }
            if (hasOverthinkingDetails) {
                Spacer(Modifier.height(9.dp))
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { detailsExpanded = !detailsExpanded }
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (detailsExpanded) "▼ MY OVERTHINKING" else "▶ MY OVERTHINKING",
                        color = Cyan,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = .6.sp
                    )
                    Text(
                        if (detailsExpanded) "COLLAPSE" else "EXPAND",
                        color = Muted,
                        fontSize = 8.sp,
                        letterSpacing = .5.sp
                    )
                }
                if (detailsExpanded) {
                    Spacer(Modifier.height(4.dp))
                    OverthinkingDetails(message)
                }
            }
            if (message.retryable) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "RETRY REQUEST  ↻",
                    color = Cyan,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(onClick = onRetry).padding(vertical = 3.dp)
                )
            }
            Text(
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestampMillis)),
                color = Muted.copy(alpha = .7f),
                fontSize = 8.sp,
                modifier = Modifier.align(Alignment.End).padding(top = 3.dp)
            )
        }
    }
}

@Composable
private fun OverthinkingDetails(message: ChatMessage) {
    val stageLabels = listOf(
        "01 — OBSERVATION",
        "02 — SUSPICION",
        "03 — ABSURD CONNECTION",
        "04 — ESCALATION"
    )
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
            .background(Panel)
            .border(1.dp, Line, RoundedCornerShape(13.dp))
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        message.thoughts.orEmpty().filter(String::isNotBlank).forEachIndexed { index, thought ->
            Column {
                Text(
                    stageLabels.getOrElse(index) { "0${index + 1} — INVESTIGATION" },
                    color = Cyan,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = .55.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(thought.trim(), color = White, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        message.reason?.takeIf(String::isNotBlank)?.let { reason ->
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                    .background(PanelRaised)
                    .border(1.dp, Cyan.copy(alpha = .22f), RoundedCornerShape(11.dp))
                    .padding(10.dp)
            ) {
                Text(
                    "05 — THE BIG REVELATION",
                    color = Cyan,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = .55.sp
                )
                Spacer(Modifier.height(5.dp))
                Text(reason.trim(), color = White, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        message.innerMonologue?.takeIf(String::isNotBlank)?.let { monologue ->
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFF101820))
                    .border(1.dp, Line, RoundedCornerShape(11.dp))
                    .padding(10.dp)
            ) {
                Text(
                    "[ INNER MONOLOGUE ]",
                    color = Muted,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = .55.sp
                )
                Spacer(Modifier.height(5.dp))
                Text("“${monologue.trim()}”", color = White, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
    }
}

private fun ChatMessage.hasOverthinkingDetails(): Boolean =
    thoughts.orEmpty().any(String::isNotBlank) ||
        !reason.isNullOrBlank() ||
        !innerMonologue.isNullOrBlank()

@Composable
fun SectionLabel(title: String, tag: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.05.sp)
        Text(tag, color = Muted, fontSize = 7.sp, letterSpacing = .65.sp)
    }
}
