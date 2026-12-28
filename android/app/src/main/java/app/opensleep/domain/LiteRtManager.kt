package app.opensleep.domain

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

sealed class LiteRtState {
    object Unloaded : LiteRtState()
    object Loading : LiteRtState()
    object Ready : LiteRtState()
    data class Error(val message: String) : LiteRtState()
}

class LiteRtManager(private val context: Context) {

    private var engine: Engine? = null

    /**
     * [speculativeDecoding] applies on the GPU, to a file with a drafter model in it. [npu]: a model compiled for this
     * phone's NPU, which has its context size built in.
     */
    @OptIn(ExperimentalApi::class)
    suspend fun loadModel(
        modelPath: String,
        contextWindowSize: Int,
        useGpu: Boolean,
        speculativeDecoding: Boolean = true,
        npu: Boolean = false
    ): LiteRtState = withContext(Dispatchers.IO) {
        runCatching { engine?.close() }
        engine = null

        try {
            // LiteRT-LM's library binds its file calls when it is first loaded, whichever model that is for.
            if (android.os.Process.is64Bit()) SharedModelFiles.install(context)
            ExperimentalFlags.enableSpeculativeDecoding =
                speculativeDecoding && useGpu && !npu && fileHasMtpDrafter(modelPath)
            val selectedBackend = when {
                npu -> Backend.NPU(npuLibraryDir())
                useGpu -> Backend.GPU()
                else -> Backend.CPU()
            }
            val config = EngineConfig(
                modelPath = modelPath,
                backend = selectedBackend,
                visionBackend = null,
                audioBackend = null,
                cacheDir = context.cacheDir.absolutePath,
                maxNumTokens = if (npu) null else contextWindowSize
            )
            val e = Engine(config)
            e.initialize()
            engine = e
            LiteRtState.Ready
        } catch (t: Throwable) {
            LiteRtState.Error(t.message ?: "Unknown error loading model")
        }
    }

    /** From LLM Hub: turning speculative decoding on for a file without an MTP drafter fails engine creation. */
    @OptIn(ExperimentalApi::class)
    private fun fileHasMtpDrafter(path: String): Boolean = runCatching {
        ModelInfo.from(path).use { (it as? ModelInfo.Llm)?.hasSpeculativeDecodingSupport() == true }
    }.onFailure { Log.w("LiteRtManager", "Could not read model info of $path", it) }.getOrDefault(false)

    /**
     * LiteRT loads the first NPU dispatch library it finds in the folder, so this phone's own is put in one by itself
     * (as LLM Hub does).
     */
    private fun npuLibraryDir(): String {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val soc = com.llmhub.llmhub.data.DeviceInfo.getDeviceSoc()
        val vendor = when {
            soc.startsWith("MT", ignoreCase = true) -> "MediaTek"
            soc.startsWith("Tensor", ignoreCase = true) -> "GoogleTensor"
            else -> return nativeDir
        }
        val library = "libLiteRtDispatch_$vendor.so"
        val dir = File(context.filesDir, "litertlm_npu/$vendor").apply { mkdirs() }
        val source = File(nativeDir, library)
        File(dir, library).let { if (it.length() != source.length()) source.copyTo(it, overwrite = true) }
        return dir.absolutePath
    }

    @OptIn(ExperimentalApi::class)
    fun sendMessage(
        conversationHistory: List<Pair<String, String>>, // (role, content)
        newMessage: String,
        systemPrompt: String
    ): Flow<String> = flow {
        val e = engine ?: error("Engine not loaded")

        val config = ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            initialMessages = conversationHistory.map { (role, content) ->
                if (role == "user") Message.user(content) else Message.model(content)
            }
        )

        e.createConversation(config).use { conversation ->
            conversation.sendMessageAsync(newMessage)
                .catch { t -> emit("[Error: ${t.message}]") }
                .collect { message ->
                    emit(message.toString())
                }
            // Only the device tests turn this on, before loading the model.
            if (ExperimentalFlags.enableBenchmark) conversation.getBenchmarkInfo().let {
                Log.i("LiteRtManager", "prefill %.1f tok/s, decode %.1f tok/s"
                    .format(Locale.ROOT, it.lastPrefillTokensPerSecond, it.lastDecodeTokensPerSecond))
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Freeing an engine can take seconds, so never on the main thread. */
    suspend fun unload() = withContext(Dispatchers.IO) {
        engine?.close()
        engine = null
    }
}
