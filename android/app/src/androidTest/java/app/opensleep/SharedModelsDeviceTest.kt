package app.opensleep

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.opensleep.domain.BackendSettings
import app.opensleep.domain.ChatEngine
import app.opensleep.domain.ChatModel
import app.opensleep.domain.LiteRtManager
import app.opensleep.domain.LiteRtState
import app.opensleep.domain.LlmHubModels
import app.opensleep.domain.LlmHubState
import app.opensleep.domain.ModelDownloadManager
import app.opensleep.domain.ReplyFilter
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.mlkit.genai.common.FeatureStatus
import com.llmhub.llmhub.data.GeminiNano
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Answers one question with models downloaded in LLM Hub, through the app's own [ChatEngine], on every backend the model
 * offers. Needs a phone with LLM Hub and at least one model in it; it changes nothing there. `-e model <part of a name>`
 * limits it to matching models and `-e backend <CPU, GPU or NPU>` to one backend. The engines log prefill and decode
 * tok/s; without flash streaming, llama.cpp logs decode only.
 */
@OptIn(ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class SharedModelsDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val filter = InstrumentationRegistry.getArguments().getString("model").orEmpty()
    private val onlyBackend = InstrumentationRegistry.getArguments().getString("backend")
    private val hub = LlmHubModels(context)

    @Before
    fun measureSpeed() {
        ExperimentalFlags.enableBenchmark = true
    }

    @After
    fun stopMeasuring() {
        ExperimentalFlags.enableBenchmark = false
    }

    @Test
    fun sharedModelsAnswer() = runBlocking {
        val state = hub.refresh()
        assertTrue("LLM Hub shares nothing here: $state", state is LlmHubState.Ready)
        val models = (state as LlmHubState.Ready).models
        models.forEach { Log.i(TAG, "shared: $it") }
        val chosen = models.filter { it.name.contains(filter, ignoreCase = true) }
        assertTrue("no shared model matches '$filter'", chosen.isNotEmpty())

        val downloads = ModelDownloadManager(context)
        val engine = ChatEngine(context, LiteRtManager(context), downloads, hub)
        for (model in chosen) {
            val chat = ChatModel.Shared(model.name)
            val saved = downloads.backendSettings(chat)
            try {
                for (backend in BackendSettings.backendsOf(model, saved.flashStreaming)) {
                    if (onlyBackend != null && !backend.name.equals(onlyBackend, ignoreCase = true)) continue
                    val label = "${model.name} on $backend"
                    downloads.setBackendSettings(chat, saved.copy(backend = backend))
                    Log.i(TAG, "$label: loading")
                    assertEquals(label, LiteRtState.Ready, engine.load(chat))
                    val reply = ReplyFilter()
                    engine.reply(listOf("user" to "My name is Robin.", "assistant" to "Nice to meet you, Robin."),
                        "What is my name? Then give me three short tips for better sleep.",
                        "You are a friendly sleep coach.").collect { reply.add(it) }
                    val answer = reply.finish()
                    Log.i(TAG, "$label: $answer")
                    assertTrue("$label answered: $answer", answer.contains("Robin", ignoreCase = true))
                    engine.unload()
                }
            } finally {
                downloads.setBackendSettings(chat, saved)
            }
        }
    }

    /** The setting OpenSleep's own Gemma downloads load with, on LLM Hub's copy of the same model. */
    @Test
    fun speculativeDecodingAnswers() = runBlocking {
        val model = (hub.refresh() as? LlmHubState.Ready)?.models.orEmpty()
            .firstOrNull { it.modelFormat == "litertlm" && it.name.contains("Gemma-4 E") }
        assumeTrue(model != null)
        val manager = LiteRtManager(context)
        for (gpu in listOf(true, false)) {
            assertEquals(LiteRtState.Ready, manager.loadModel(model!!.path, 4096, useGpu = gpu, speculativeDecoding = true))
            val on = ExperimentalFlags.enableSpeculativeDecoding
            val answer = StringBuilder()
            manager.sendMessage(listOf("user" to "My name is Robin.", "assistant" to "Nice to meet you, Robin."),
                "What is my name? Then count from 1 to 30.", "You are a friendly sleep coach.").collect(answer::append)
            Log.i(TAG, "${model.name}: gpu=$gpu, speculative=$on: $answer")
            assertEquals(gpu, on)
            assertTrue("$answer", answer.contains("Robin") && answer.contains("30"))
            manager.unload()
        }
    }

    @Test
    fun sharedModelsAreReadOnly() = runBlocking {
        val models = (hub.refresh() as? LlmHubState.Ready)?.models.orEmpty()
        assumeTrue(models.isNotEmpty())
        val descriptor = LlmHubModels.open(context, models.first().name)!!
        descriptor.use {
            assertEquals(OsConstants.O_RDONLY, Os.fcntlInt(it.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE)
            try {
                Os.write(it.fileDescriptor, byteArrayOf(0), 0, 1)
                throw AssertionError("a shared model could be written")
            } catch (e: ErrnoException) {
                assertEquals(OsConstants.EBADF, e.errno)
            }
        }
    }

    @Test
    fun geminiNanoAnswersWhereThePhoneHasIt() = runBlocking {
        val status = GeminiNano.status(context)
        Log.i(TAG, "Gemini Nano status: $status")
        assumeTrue(status == FeatureStatus.AVAILABLE)
        val engine = ChatEngine(context, LiteRtManager(context), ModelDownloadManager(context), hub)
        assertEquals(LiteRtState.Ready, engine.load(ChatModel.Nano))
        val reply = ReplyFilter()
        engine.reply(emptyList(), "Say hello.", "You are a friendly sleep coach.").collect { reply.add(it) }
        assertTrue(reply.finish().isNotBlank())
        engine.unload()
    }

    private companion object {
        const val TAG = "SharedModelsTest"
    }
}
