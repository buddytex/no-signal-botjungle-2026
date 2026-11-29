package com.overthinker.bot

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.overthinker.bot.ai.ConversationManager
import com.overthinker.bot.ai.GeminiApiClient
import com.overthinker.bot.ai.InvalidOverthinkerResponse
import com.overthinker.bot.ai.OverthinkerResponseValidator
import com.overthinker.bot.behaviour.BehaviourDirector
import com.overthinker.bot.behaviour.FoodCategory
import com.overthinker.bot.behaviour.FoodExpression
import com.overthinker.bot.behaviour.FoodNarrationBeat
import com.overthinker.bot.behaviour.FoodPerformance
import com.overthinker.bot.behaviour.FoodReaction
import com.overthinker.bot.behaviour.FoodTopic
import com.overthinker.bot.behaviour.FoodTopicDetector
import com.overthinker.bot.behaviour.PerformanceCapability
import com.overthinker.bot.behaviour.PerformancePhase
import com.overthinker.bot.behaviour.PerformanceSpeech
import com.overthinker.bot.behaviour.ReactionIntensity
import com.overthinker.bot.behaviour.ReactionSelector
import com.overthinker.bot.behaviour.ReactionVariant
import com.overthinker.bot.core.SimulationManager
import com.overthinker.bot.core.SimulationScenario
import com.overthinker.bot.core.SupervisorDecision
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.ui.FaceExpression
import com.overthinker.bot.ui.OverthinkerExpressionEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class FoodPerformanceTest {
    private val apple = FoodTopic("apple", FoodCategory.FRUIT)
    private val performance = FoodPerformance(
        apple, "An apple travels in my lunchbox.", "The apple has a commuter pass.",
        listOf(
            FoodNarrationBeat(FoodExpression.SUSPICIOUS, "The apple has a commuter pass."),
            FoodNarrationBeat(FoodExpression.CONFUSED, "Am I jealous of a fruit?")
        ),
        FoodExpression.CONFUSED, FoodReaction.PANIC, ReactionIntensity.LOW, "Even the imaginary wall looks puzzled."
    )

    @Test
    fun detectorRecognizesFoodWithBoundariesAndContext() {
        val detector = FoodTopicDetector()
        val cases = mapOf(
            "Apple." to apple,
            "I like bananas." to FoodTopic("banana", FoodCategory.FRUIT),
            "Why is pizza round?" to FoodTopic("pizza", FoodCategory.MEAL),
            "What should I eat?" to FoodTopic("food", FoodCategory.MEAL),
            "I want potato chips." to FoodTopic("potato chip", FoodCategory.SNACK),
            "Coffee, please." to FoodTopic("coffee", FoodCategory.DRINK),
            "Sandwiches" to FoodTopic("sandwich", FoodCategory.MEAL)
        )
        cases.forEach { (utterance, expected) -> assertEquals(utterance, expected, detector.detect(utterance)) }
        listOf(
            "The phone company Apple launched a product.", "The weather is nice.", "Please open the door.",
            "You appear to be early", "Please change the date", "The orange car is parked", "Can you update my calendar?"
        ).forEach { utterance -> assertNull(utterance, detector.detect(utterance)) }
        assertEquals(
            FoodTopic("samosa", FoodCategory.SNACK),
            FoodTopicDetector(mapOf(FoodCategory.SNACK to listOf("samosa|samosas"))).detect("Two samosas")
        )
    }

    @Test
    fun admissionHasNoEffectsForIgnoredBlockedOrDuplicateInputAndStopBypassesAllOfThem() = runBlocking {
        var now = 0L
        var requests = 0
        var stops = 0
        val director = BehaviourDirector(this, nowMillis = { now })
        fun input(text: String, blocked: Boolean = false) {
            director.admit(text, OverthinkerViewModel::isImmediateStop, blocked,
                onStop = { stops++ }, onAccepted = { _, _ -> requests++ })
        }
        val before = director.state.value
        input("The weather is nice")
        input("The phone company Apple launched a product.")
        input("Pizza", blocked = true)
        assertEquals(before, director.state.value)
        assertEquals(0, requests)
        input("Apple.")
        val active = director.state.value
        input("I like bananas")
        input("Please open the door.")
        assertEquals(active, director.state.value)
        assertEquals(1, requests)
        input("Emergency stop.", blocked = true)
        assertEquals(1, stops)
        assertFalse(director.state.value.active)
        now = 2_000
        input("apple!")
        assertEquals(1, requests)
        now = 8_001
        input("apple!")
        assertEquals(2, requests)
        director.cancel()
    }

    @Test
    fun validatesBeatsTopicAndNoMovementFields() {
        val valid = validate(payload())
        assertEquals(performance, valid.performance)
        assertEquals(performance.beats.first().text, valid.speech)
        assertEquals(performance.beats.last().text, valid.innerMonologue)
        assertEquals(performance.conclusion, valid.reason)
        val food = { value: com.google.gson.JsonObject -> value.getAsJsonObject("performance") }
        val mutations: List<(com.google.gson.JsonObject) -> Unit> = listOf(
            { it.addProperty("decision", "FORWARD") },
            { it.addProperty("motor", "anything") },
            { food(it).addProperty("permission", true) },
            { food(it).addProperty("reaction", "FORWARD") },
            { food(it).addProperty("intensity", 9) },
            { food(it).getAsJsonObject("topic").addProperty("name", "pizza") },
            { food(it).getAsJsonObject("topic").addProperty("category", "MEAL") },
            { food(it).getAsJsonArray("beats")[0].asJsonObject.addProperty("expression", "ALERT") },
            { food(it).getAsJsonArray("beats")[0].asJsonObject.addProperty("text", "a".repeat(156)) },
            { food(it).getAsJsonArray("beats")[1].asJsonObject.addProperty("text", performance.beats.first().text) },
            { food(it).add("beats", JsonArray()) }
        )
        for (mutation in mutations) {
            val root = JsonParser.parseString(payload()).asJsonObject
            mutation(root)
            assertThrows(InvalidOverthinkerResponse::class.java) { validate(root.toString()) }
        }
    }

    @Test
    fun productionClientRequestsAndKeepsFoodContractInConversationHistory() = runBlocking {
        val manager = ConversationManager()
        val request = manager.begin("Apple.")
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body!!.writeTo(buffer)
            val sent = JsonParser.parseString(buffer.readUtf8()).asJsonObject
            assertEquals(GeminiApiClient.INTERACTIONS_ENDPOINT, chain.request().url.toString())
            val schema = sent.getAsJsonObject("response_format").getAsJsonObject("schema")
            val fields = schema.getAsJsonObject("properties")
            assertTrue(fields.has("performance"))
            assertFalse(fields.has("speech"))
            assertFalse(fields.has("inner_monologue"))
            val body = com.google.gson.JsonObject().apply { addProperty("output_text", payload()) }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = GeminiApiClient(apiKey = "test-only", httpClient = transport)
        val response = client.generate(
            request.history, "SIM-1", SupervisorDecision(setOf("STOP"), emptySet(), null),
            SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1"), apple
        )
        assertEquals(performance, response.performance)
        manager.complete(response)
        assertEquals(performance, validate(manager.history.last().text).performance)
    }

    @Test
    fun expressionIsSelectedBeforeTtsAndStaleCompletionCannotRestartPerformance() = runBlocking {
        val director = BehaviourDirector(this, wait = { yield() })
        val cueStarted = CompletableDeferred<Unit>()
        val lateCompletion = CompletableDeferred<Boolean>()
        var cueCount = 0
        director.setSpeech(PerformanceSpeech { _, _ ->
            cueCount++
            cueStarted.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { lateCompletion.await() }
        })
        val id = director.begin(apple)!!
        assertEquals(FaceExpression.LISTENING, director.state.value.expression)
        director.perform(id, performance)
        withTimeout(2_000) { cueStarted.await() }
        assertEquals(performance.beats.first().text, director.state.value.speechBeat)
        assertEquals(FaceExpression.SUSPICIOUS, director.state.value.expression)
        director.cancel()
        lateCompletion.complete(true)
        director.perform(id, performance)
        yield()
        assertFalse(director.state.value.active)
        assertNull(director.state.value.expression)
        assertEquals(1, cueCount)
    }

    @Test
    fun normalPerformanceRunsOneSimulatedEpilogueEvenWhenSpeechIsUnavailable() = runBlocking {
        val director = BehaviourDirector(this, selector = ReactionSelector(roll = { 0 }), wait = { yield() })
        val spoken = mutableListOf<String>()
        director.setSpeech(PerformanceSpeech { text, _ ->
            spoken.add(text)
            if (director.state.value.phase == PerformancePhase.WALL_INSPECTION) {
                assertTrue(director.state.value.simulatedWall)
            }
            false
        })
        val id = director.begin(apple)!!
        director.perform(id, performance)
        director.perform(id, performance)
        withTimeout(2_000) { while (director.state.value.active) yield() }
        director.perform(id, performance)
        assertEquals(performance.beats.map { it.text }, spoken.take(2))
        assertEquals(1, spoken.count { it.startsWith("Simulated wall inspection") })
        assertEquals(performance.closing, spoken.last())
        assertEquals(FoodReaction.PANIC, director.state.value.reaction)
    }

    @Test
    fun authorizedWallTurnCompletesOnlyAfterConclusionPlayback() = runBlocking {
        val director = BehaviourDirector(this, wait = { yield() })
        val phases = mutableListOf<PerformancePhase>()
        val conclusionStarted = CompletableDeferred<String>()
        val conclusionFinished = CompletableDeferred<Boolean>()
        director.setSpeech(PerformanceSpeech { text, _ ->
            val phase = director.state.value.phase
            phases.add(phase)
            if (phase == PerformancePhase.CONCLUSION) {
                conclusionStarted.complete(text)
                conclusionFinished.await()
            } else true
        })
        val id = director.begin(apple, wallDemoRequested = true)!!
        director.perform(id, performance)
        assertEquals(performance.conclusion, withTimeout(2_000) { conclusionStarted.await() })
        assertFalse(director.state.value.completed)
        conclusionFinished.complete(true)
        withTimeout(2_000) { while (director.state.value.active) yield() }
        assertEquals(id, director.state.value.id)
        assertTrue(director.state.value.completed)
        assertFalse(phases.contains(PerformancePhase.RECOVERY))
        assertFalse(phases.contains(PerformancePhase.WALL_INSPECTION))
    }

    @Test
    fun failedConclusionSpeechNeverCompletesWallTurn() = runBlocking {
        val director = BehaviourDirector(this, wait = { yield() })
        director.setSpeech(PerformanceSpeech { _, _ -> director.state.value.phase != PerformancePhase.CONCLUSION })
        director.perform(director.begin(apple, wallDemoRequested = true)!!, performance)
        withTimeout(2_000) { while (director.state.value.active) yield() }
        assertFalse(director.state.value.completed)
    }

    @Test
    fun stopInEachPhaseAndValidationFailurePreventFurtherBeats() = runBlocking {
        for (target in listOf(PerformancePhase.RESPONSE, PerformancePhase.REACTION, PerformancePhase.WALL_INSPECTION)) {
            val director = BehaviourDirector(this, wait = { yield() })
            val reached = CompletableDeferred<Unit>()
            val spoken = mutableListOf<String>()
            var stopped = false
            director.setSpeech(PerformanceSpeech { text, _ ->
                spoken.add(text)
                if (director.state.value.phase == target) {
                    reached.complete(Unit)
                    awaitCancellation()
                }
                true
            })
            director.perform(director.begin(apple)!!, performance)
            withTimeout(2_000) { reached.await() }
            val count = spoken.size
            director.admit("Emergency stop.", OverthinkerViewModel::isImmediateStop, blocked = true,
                onStop = { stopped = true }, onAccepted = { _, _ -> fail("STOP admitted as food") })
            yield()
            assertTrue(stopped)
            assertEquals(count, spoken.size)
            assertFalse(director.state.value.active)
            assertFalse(director.state.value.simulatedWall)
        }

        val director = BehaviourDirector(this, wait = { yield() })
        var plays = 0
        director.setSpeech(PerformanceSpeech { _, _ -> plays++; true })
        val id = director.begin(apple)!!
        director.fail(id)
        assertEquals(FaceExpression.GLITCHED, director.state.value.expression)
        director.perform(id, performance)
        withTimeout(2_000) { while (director.state.value.active) yield() }
        assertEquals(0, plays)
    }

    @Test
    fun selectorWeightsCuesPenalizesRecentChoicesAndFiltersCapabilities() {
        val weights = mutableListOf<Int>()
        val selector = ReactionSelector(roll = { max -> weights.add(max); 0 })
        val stationary = setOf(PerformanceCapability.STATIONARY)
        assertEquals(FoodReaction.PANIC, selector.select(FoodReaction.PANIC, stationary)?.reaction)
        assertEquals(125, weights.first())
        assertEquals(FoodReaction.OPERATION, selector.select(FoodReaction.PANIC, stationary)?.reaction)
        assertNull(selector.select(FoodReaction.RETREAT, emptySet()))
        val unavailable = ReactionVariant(FoodReaction.RETREAT, 200, PerformanceCapability.CALIBRATED_NAVIGATION, emptyList())
        assertNull(ReactionSelector(roll = { 0 }, variants = listOf(unavailable)).select(FoodReaction.RETREAT, stationary))
    }

    @Test
    fun alertOverridesBenchAndPerformanceAndBenchShiveringOverridesFood() {
        val engine = OverthinkerExpressionEngine
        assertEquals(FaceExpression.ALERT, engine.priorityFace(true, BenchPhase.SHIVERING, true, FaceExpression.PANIC))
        assertEquals(FaceExpression.SHIVERING, engine.priorityFace(false, BenchPhase.SHIVERING, true, FaceExpression.PANIC))
        assertEquals(FaceExpression.PANIC, engine.priorityFace(false, BenchPhase.IDLE, false, FaceExpression.PANIC))
    }

    private fun validate(json: String) =
        OverthinkerResponseValidator.parseAndValidate(json, "SIM-1", setOf("FORWARD", "STOP"), true, apple)

    private fun payload() = """
        {
          "scan_id":"SIM-1","emotion":"CONFUSED","thoughts":["A fruit.","A ticket.","A train.","A commuter."],
          "decision":"DO_NOTHING","outcome":"CONVERSE","commitment":"SHORT","confidence":0.9,"blocked_by":null,
          "performance":{
            "topic":{"name":"apple","category":"FRUIT"},
            "premise":"An apple travels in my lunchbox.",
            "conclusion":"The apple has a commuter pass.",
            "beats":[
              {"expression":"SUSPICIOUS","text":"The apple has a commuter pass."},
              {"expression":"CONFUSED","text":"Am I jealous of a fruit?"}
            ],
            "primary_emotion":"CONFUSED","reaction":"PANIC","intensity":"LOW","closing":"Even the imaginary wall looks puzzled."
          }
        }
    """.trimIndent()
}
