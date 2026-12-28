package app.opensleep.domain

import android.content.Context
import com.llmhub.llmhub.data.DeviceInfo
import com.llmhub.llmhub.data.GeminiNano
import com.llmhub.llmhub.data.LLMModel
import com.llmhub.llmhub.inference.GeminiNanoInferenceService
import com.llmhub.llmhub.inference.InferenceService
import com.llmhub.llmhub.inference.LlamaCppInferenceService
import com.llmhub.llmhub.inference.LlmBackend
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The model the sleep coach answers with. [key] is what is saved in the settings. */
sealed interface ChatModel {
    val key: String
    val displayName: String

    /** One of OpenSleep's own models, downloaded in OpenSleep or, failing that, in LLM Hub. */
    data class Downloaded(val variant: ModelVariant) : ChatModel {
        override val key get() = variant.name
        override val displayName get() = variant.displayName
    }

    /** A model of LLM Hub's, by its name there. */
    data class Shared(val name: String) : ChatModel {
        override val key get() = KEY_PREFIX + name
        override val displayName get() = name
    }

    /** Gemini Nano, which belongs to the system. */
    data object Nano : ChatModel {
        override val key get() = "gemini_nano"
        override val displayName get() = GeminiNano.NAME
    }

    companion object {
        private const val KEY_PREFIX = "llmhub:"

        fun fromKey(key: String?): ChatModel? = when {
            key == null -> null
            key == Nano.key -> Nano
            key.startsWith(KEY_PREFIX) -> Shared(key.removePrefix(KEY_PREFIX))
            else -> ModelVariant.entries.find { it.name == key }?.let(::Downloaded)
        }
    }
}

/** Runs the chosen [ChatModel] on its engine: LiteRT-LM, LLM Hub's llama.cpp, or Gemini Nano. One is loaded at a time. */
class ChatEngine(
    private val context: Context,
    private val liteRt: LiteRtManager,
    private val downloads: ModelDownloadManager,
    private val hub: LlmHubModels,
) {
    /** What a load depends on: any change needs a new one. */
    private data class Loaded(val model: ChatModel, val contextSize: Int, val useGpu: Boolean, val backend: BackendSettings)

    private val lock = Mutex()
    private var loaded: Loaded? = null
    /** The llama.cpp or Gemini Nano service in use; null while LiteRT-LM is. */
    private var service: InferenceService? = null
    private var serviceModel: LLMModel? = null

    fun isLoaded(model: ChatModel): Boolean = loaded == wanted(model)

    private fun wanted(model: ChatModel) =
        Loaded(model, downloads.contextSize(model), downloads.useGpu.value, downloads.backendSettings(model))

    /** The model to answer with when none was picked: the first of OpenSleep's own that is downloaded, here or in LLM Hub. */
    suspend fun defaultModel(): ChatModel? {
        val variant = ModelVariant.entries.firstOrNull(downloads::isModelDownloaded)
            ?: (hub.refresh() as? LlmHubState.Ready)?.let { ready -> ModelVariant.entries.firstOrNull { ready.copyOf(it) != null } }
        return variant?.let { ChatModel.Downloaded(it) }
    }

    suspend fun load(model: ChatModel): LiteRtState = lock.withLock {
        val wanted = wanted(model)
        if (loaded == wanted) return@withLock LiteRtState.Ready
        unloadLocked()
        val state = try {
            when (model) {
                is ChatModel.Downloaded -> loadOwn(model.variant, wanted)
                is ChatModel.Shared -> loadShared(model, wanted)
                ChatModel.Nano -> start(
                    GeminiNanoInferenceService(context),
                    LLMModel(name = GeminiNano.NAME, path = GeminiNano.URL, modelFormat = GeminiNano.FORMAT),
                    LlmBackend.CPU,
                    // The system's own reply limit.
                    maxTokens = null,
                    contextSize = null,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LiteRtState.Error(e.message ?: "Unknown error loading model")
        }
        if (state is LiteRtState.Ready) loaded = wanted
        state
    }

    private suspend fun loadOwn(variant: ModelVariant, wanted: Loaded): LiteRtState {
        val shared = if (downloads.isModelDownloaded(variant)) null
            else hub.copyOf(variant) ?: return LiteRtState.Error("${variant.displayName} is not downloaded")
        val path = shared?.path ?: downloads.getModelPath(variant)
        if (variant.isGguf) return loadGguf(variant.ggufModel(path), wanted)
        return liteRt.loadModel(path, wanted.contextSize, wanted.useGpu && shared?.supportsGpu != false)
    }

    private suspend fun loadShared(model: ChatModel.Shared, wanted: Loaded): LiteRtState {
        val shared = hub.find(model.name) ?: return LiteRtState.Error("${model.name} is no longer in LLM Hub")
        if (shared.modelFormat == "gguf") return loadGguf(shared, wanted)
        return liteRt.loadModel(
            shared.path,
            wanted.contextSize.coerceAtMost(shared.contextWindowSize),
            useGpu = wanted.backend.backendFor(shared) == ModelBackend.GPU,
            // LLM Hub's own default for every model.
            speculativeDecoding = false,
            npu = shared.npu,
        )
    }

    private suspend fun loadGguf(model: LLMModel, wanted: Loaded): LiteRtState {
        // Before the engine's native library, whichever model that is first loaded for: see SharedModelFiles.install.
        SharedModelFiles.install(context)
        DeviceInfo.init(context)
        val contextSize = wanted.contextSize.coerceAtMost(model.contextWindowSize)
        val backend = wanted.backend.backendFor(model)
        return start(
            LlamaCppInferenceService(context),
            model.copy(flashStreaming = wanted.backend.flashStreaming),
            // For LLM Hub's engine the NPU is a device of the GPU backend.
            if (backend == ModelBackend.CPU) LlmBackend.CPU else LlmBackend.GPU,
            // llama.cpp stops at the end of the context whatever is left of this.
            maxTokens = contextSize,
            contextSize = contextSize,
            deviceId = if (backend == ModelBackend.NPU) "dev0" else null,
            gpuLayers = wanted.backend.gpuLayers,
        )
    }

    private suspend fun start(
        engine: InferenceService,
        model: LLMModel,
        backend: LlmBackend,
        maxTokens: Int?,
        contextSize: Int?,
        deviceId: String? = null,
        gpuLayers: Int? = null,
    ): LiteRtState {
        // The coach answers directly; models that always reason still do, and ReplyFilter hides it.
        engine.setGenerationParameters(
            maxTokens = maxTokens, topK = null, topP = null, temperature = null, nGpuLayers = gpuLayers,
            enableThinking = false, contextWindow = contextSize,
        )
        if (!engine.loadModel(model, backend, deviceId)) return LiteRtState.Error("${model.name} did not load")
        service = engine
        serviceModel = model
        return LiteRtState.Ready
    }

    /** Streams the reply of the loaded model, reasoning included (see [ReplyFilter]). */
    fun reply(history: List<Pair<String, String>>, message: String, systemPrompt: String): Flow<String> = flow {
        val engine = service
        val model = serviceModel
        if (engine == null || model == null) {
            emitAll(liteRt.sendMessage(history, message, systemPrompt))
        } else {
            emitAll(engine.generateResponseStream(transcript(history, message, systemPrompt), model))
        }
    }

    suspend fun unload() = lock.withLock { unloadLocked() }

    private suspend fun unloadLocked() {
        loaded = null
        service?.unloadModel()
        service = null
        serviceModel = null
        liteRt.unload()
    }

    companion object {
        /** The chat as LLM Hub's engines read it: role-labelled turns, then the open assistant turn. */
        internal fun transcript(history: List<Pair<String, String>>, message: String, systemPrompt: String): String = buildString {
            append("system: ").append(systemPrompt.trim()).append("\n\n")
            for ((role, content) in history) {
                if (content.isNotBlank()) append(role).append(": ").append(content.trim()).append("\n\n")
            }
            append("user: ").append(message.trim()).append("\n\nassistant:")
        }
    }
}
