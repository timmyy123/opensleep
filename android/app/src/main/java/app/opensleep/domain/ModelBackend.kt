package app.opensleep.domain

import com.llmhub.llmhub.data.LLMModel

/** Where a model runs. [NPU] is the Hexagon NPU of a Snapdragon, for GGUF models. */
enum class ModelBackend { CPU, GPU, NPU }

/**
 * LLM Hub's backend settings for one of its models or OpenSleep's own GGUF, chosen in OpenSleep for OpenSleep only. The defaults are LLM Hub's
 * own. [gpuLayers] is null for as many as fit.
 */
data class BackendSettings(
    val backend: ModelBackend = ModelBackend.CPU,
    val gpuLayers: Int? = null,
    val flashStreaming: Boolean = true,
) {
    /** The backend that is used: a saved choice the model does not offer (any more) falls back as in LLM Hub. */
    fun backendFor(model: LLMModel): ModelBackend = when {
        model.gpuOnly -> ModelBackend.GPU
        backend in backendsOf(model, flashStreaming) -> backend
        else -> ModelBackend.CPU
    }

    companion object {
        /** The backends to choose from; a single one means there is nothing to choose. */
        fun backendsOf(model: LLMModel, flashStreaming: Boolean): List<ModelBackend> = when {
            model.gpuOnly -> listOf(ModelBackend.GPU)
            model.npu || !model.supportsGpu -> listOf(ModelBackend.CPU)
            // Flash streaming reads the prompt on the NPU only when the NPU can multiply by every expert's type.
            model.hexagon && !(model.isMoe && flashStreaming && !model.hexagonStreams) ->
                listOf(ModelBackend.CPU, ModelBackend.GPU, ModelBackend.NPU)
            else -> listOf(ModelBackend.CPU, ModelBackend.GPU)
        }

        /** The most layers the "GPU layers" setting goes up to, or 0 when the model has no such setting on [backend]. */
        fun maxGpuLayers(model: LLMModel, backend: ModelBackend, flashStreaming: Boolean, contextSize: Int): Int = when {
            model.modelFormat != "gguf" || model.layers <= 0 || backend == ModelBackend.CPU -> 0
            // The prompt is read on the GPU or NPU and the reply written on the CPU: there are no layers to place.
            model.isMoe && flashStreaming -> 0
            backend == ModelBackend.NPU -> model.hexagonLayerCap(contextSize)
            else -> model.layers
        }
    }
}
