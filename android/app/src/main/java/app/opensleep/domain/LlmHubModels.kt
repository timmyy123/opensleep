package app.opensleep.domain

import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.llmhub.llmhub.data.DeviceInfo
import com.llmhub.llmhub.data.LLMModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What OpenSleep can use of LLM Hub's downloaded models. */
sealed interface LlmHubState {
    /** Not looked up yet, or a 32-bit phone, where LLM Hub's models do not run. */
    data object Unavailable : LlmHubState
    /** LLM Hub is not on this phone. */
    data object Missing : LlmHubState
    /** An LLM Hub from before it shared its models. */
    data object NeedsUpdate : LlmHubState
    data class Ready(val models: List<LLMModel>) : LlmHubState {
        /** LLM Hub's download of the same file as [variant], from the same commit. */
        fun copyOf(variant: ModelVariant): LLMModel? = models.firstOrNull { isCopy(it, variant) }

        /** The models OpenSleep does not list itself. */
        val others: List<LLMModel> get() = models.filter { model -> ModelVariant.entries.none { isCopy(model, it) } }

        // An imported file can have any content under that name.
        private fun isCopy(model: LLMModel, variant: ModelVariant) =
            model.source != "Custom" && model.path.substringAfterLast('/') == variant.fileName
    }
}

/**
 * The language models downloaded in LLM Hub, read-only, through LLM Hub's SharedModelsProvider. Downloading and deleting
 * them stays in LLM Hub.
 */
class LlmHubModels(private val context: Context) {

    private val _state = MutableStateFlow<LlmHubState>(LlmHubState.Unavailable)
    val state = _state.asStateFlow()

    /** Asks LLM Hub again: its models can change while OpenSleep is in the background. */
    suspend fun refresh(): LlmHubState = withContext(Dispatchers.IO) {
        read().also { _state.value = it }
    }

    /** The shared model with this name, or null when LLM Hub no longer has it. */
    suspend fun find(name: String): LLMModel? = (refresh() as? LlmHubState.Ready)?.models?.firstOrNull { it.name == name }

    /** LLM Hub's download of [variant], or null when it has none. */
    suspend fun copyOf(variant: ModelVariant): LLMModel? = (refresh() as? LlmHubState.Ready)?.copyOf(variant)

    private fun read(): LlmHubState {
        if (!android.os.Process.is64Bit()) return LlmHubState.Unavailable
        val hub = hubPackage(context)
        if (!isTrusted(context, hub)) return LlmHubState.Missing
        if (context.packageManager.resolveContentProvider("$hub.models", 0) == null) return LlmHubState.NeedsUpdate
        return try {
            val models = context.contentResolver.query(modelsUri(hub), null, null, null, null)?.use(::readModels).orEmpty()
            LlmHubState.Ready(models.filter(::runsHere))
        } catch (e: Exception) {
            Log.w(TAG, "LLM Hub did not list its models", e)
            LlmHubState.NeedsUpdate
        }
    }

    companion object {
        private const val TAG = "LlmHubModels"

        /** LLM Hub's page on Google Play. */
        const val STORE_LISTING = "https://play.google.com/store/apps/details?id=app.llmhub"

        /** Whether that page is public. It is not found while LLM Hub is in closed testing, so nothing links to it yet. */
        const val STORE_LISTING_PUBLIC = false

        /** LLM Hub's signing certificates (SHA-256): Google Play, and the APK on its GitHub releases. */
        private val HUB_CERTIFICATES = listOf(
            "d17b5cebab464d195a6445ad064a821f3e3b137941fd82d9f14d5b08f7e2a3cd",
            "5bf2cbfeba01f5a6d2ba30f0ca8cc2439aa94726007796a217223d5ea5e62cd4",
        )

        /** LLM Hub on Google Play; the preview build of OpenSleep talks to LLM Hub's preview build. */
        private fun hubPackage(context: Context): String =
            if (context.packageName.endsWith(".preview")) "app.llmhub.preview" else "app.llmhub"

        private fun modelsUri(hub: String): Uri = Uri.parse("content://$hub.models/llm")

        /** The installed app really is LLM Hub: one of its certificates, or OpenSleep's own (preview builds). */
        private fun isTrusted(context: Context, hub: String): Boolean {
            val packages = context.packageManager
            return HUB_CERTIFICATES.any { hex ->
                val hash = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                packages.hasSigningCertificate(hub, hash, PackageManager.CERT_INPUT_SHA256)
            } || packages.checkSignatures(context.packageName, hub) == PackageManager.SIGNATURE_MATCH
        }

        /** A read-only descriptor of a shared model's file, or null when LLM Hub does not have it. */
        internal fun open(context: Context, name: String): ParcelFileDescriptor? {
            val hub = hubPackage(context)
            if (!isTrusted(context, hub)) return null
            return context.contentResolver.openFileDescriptor(modelsUri(hub).buildUpon().appendPath(name).build(), "r")
        }

        /**
         * Snapdragon NPU builds (Gemma-3 1B) need Qualcomm's 30 to 150 MB runtime, which OpenSleep does not carry. The
         * other makers' NPU builds use the runtime in the phone.
         */
        private fun runsHere(model: LLMModel): Boolean = !model.npu || !DeviceInfo.isSnapdragon()

        internal fun readModels(cursor: Cursor): List<LLMModel> {
            fun text(column: String): String? =
                cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getString)
            fun number(column: String): Long =
                cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong) ?: 0L
            return buildList {
                while (cursor.moveToNext()) {
                    val name = text("name") ?: continue
                    val fileName = text("file_name") ?: continue
                    val format = text("format")?.takeIf { it == "gguf" || it == "litertlm" } ?: continue
                    add(
                        LLMModel(
                            name = name,
                            path = SharedModelFiles.pathOf(name, fileName),
                            modelFormat = format,
                            sizeBytes = number("size_bytes"),
                            contextWindowSize = number("context_size").toInt().takeIf { it > 0 } ?: 4096,
                            supportsThinking = number("thinking") == 1L,
                            supportsGpu = number("gpu") == 1L,
                            gpuOnly = number("gpu_only") == 1L,
                            npu = number("npu") == 1L,
                            isMoe = number("moe") == 1L,
                            source = text("source").orEmpty(),
                            promptTemplate = text("prompt_template"),
                            layers = number("layers").toInt(),
                            hexagon = number("hexagon") == 1L,
                            hexagonStreams = number("hexagon_streams") == 1L,
                            hexagonLayers = text("hexagon_layers")?.split(',')?.mapNotNull(String::toIntOrNull).orEmpty(),
                        ),
                    )
                }
            }
        }
    }
}
