package app.opensleep.domain

import com.llmhub.llmhub.data.LLMModel
import com.llmhub.llmhub.inference.ThinkingSentinels.END_THINK
import com.llmhub.llmhub.inference.ThinkingSentinels.THINK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatEngineTest {

    @Test
    fun `a saved model is read back`() {
        for (model in listOf(ChatModel.Downloaded(ModelVariant.E2B), ChatModel.Downloaded(ModelVariant.LFM3), ChatModel.Shared("LFM3 1.7B (Q4_0)"), ChatModel.Nano)) {
            assertEquals(model, ChatModel.fromKey(model.key))
        }
        // As saved by versions before LLM Hub's models and Gemini Nano.
        assertEquals(ChatModel.Downloaded(ModelVariant.E4B), ChatModel.fromKey("E4B"))
        assertNull(ChatModel.fromKey(null))
        assertNull(ChatModel.fromKey("gone"))
    }

    @Test
    fun `the transcript ends with the open assistant turn`() {
        val transcript = ChatEngine.transcript(listOf("user" to "Hi", "assistant" to "Hello"), "How did I sleep?", "You are a coach.")
        assertEquals("system: You are a coach.\n\nuser: Hi\n\nassistant: Hello\n\nuser: How did I sleep?\n\nassistant:", transcript)
    }

    @Test
    fun `reasoning stays out of the reply while it streams`() {
        val filter = ReplyFilter()
        assertEquals("", filter.add(THINK))
        assertEquals("", filter.add("Let me see"))
        assertEquals("", filter.add(END_THINK))
        assertEquals("You slept", filter.add("\nYou slept"))
        assertEquals("You slept well.", filter.add(" well."))
        assertEquals("You slept well.", filter.finish())
    }

    @Test
    fun `a reply cut off inside its reasoning is still shown`() {
        val filter = ReplyFilter()
        filter.add(THINK + "Only thoughts")
        assertEquals("Only thoughts", filter.finish())
    }

    @Test
    fun `reasoning marked only at its end is left out too`() {
        // As LFM3 1.7B wrote it on the tablet with its reasoning turned off.
        val filter = ReplyFilter()
        assertEquals("Robin", filter.add("Robin"))
        assertEquals("", filter.add("</think>"))
        assertEquals("Your name is Robin.", filter.add("Your name is Robin."))
        assertEquals("Your name is Robin.", filter.finish())
    }

    private val granite = LLMModel(
        name = "Granite 4.2 8B (Q4_0)", path = "/llmhub-shared/g/granite.gguf", modelFormat = "gguf", supportsGpu = true, layers = 41,
        hexagon = true, hexagonStreams = true, hexagonLayers = listOf(22, 21, 20, 19, 18, 17, 16, 15),
    )

    @Test
    fun `a shared model offers the backends LLM Hub offers`() {
        val (cpu, gpu, npu) = ModelBackend.entries
        assertEquals(listOf(cpu, gpu, npu), BackendSettings.backendsOf(granite, flashStreaming = true))
        assertEquals(listOf(cpu, gpu), BackendSettings.backendsOf(granite.copy(hexagon = false), true))
        assertEquals(listOf(cpu), BackendSettings.backendsOf(granite.copy(supportsGpu = false), true))
        assertEquals(listOf(gpu), BackendSettings.backendsOf(granite.copy(modelFormat = "litertlm", gpuOnly = true), true))
        // Experts the NPU cannot multiply by rule it out only while they are streamed.
        val moe = granite.copy(isMoe = true, hexagonStreams = false)
        assertEquals(listOf(cpu, gpu), BackendSettings.backendsOf(moe, flashStreaming = true))
        assertEquals(listOf(cpu, gpu, npu), BackendSettings.backendsOf(moe, flashStreaming = false))
        assertEquals(cpu, BackendSettings(npu).backendFor(moe))
        assertEquals(cpu, BackendSettings().backendFor(granite))
        assertEquals(gpu, BackendSettings().backendFor(granite.copy(gpuOnly = true)))
    }

    @Test
    fun `the layers setting ends at what fits`() {
        assertEquals(0, BackendSettings.maxGpuLayers(granite, ModelBackend.CPU, true, 4096))
        assertEquals(41, BackendSettings.maxGpuLayers(granite, ModelBackend.GPU, true, 4096))
        assertEquals(19, BackendSettings.maxGpuLayers(granite, ModelBackend.NPU, true, 4096))
        assertEquals(18, BackendSettings.maxGpuLayers(granite, ModelBackend.NPU, true, 4097))
        assertEquals(15, BackendSettings.maxGpuLayers(granite, ModelBackend.NPU, true, 8192))
        assertEquals(0, BackendSettings.maxGpuLayers(granite.copy(isMoe = true), ModelBackend.GPU, true, 4096))
        assertEquals(41, BackendSettings.maxGpuLayers(granite.copy(isMoe = true), ModelBackend.GPU, false, 4096))
    }

    @Test
    fun `only LFM3 runs on llama cpp and has backend options`() {
        assertEquals(listOf(ModelVariant.LFM3), ModelVariant.entries.filter { it.isGguf })
        val model = ModelVariant.LFM3.ggufModel("/models/${ModelVariant.LFM3.fileName}")
        assertEquals("gguf", model.modelFormat)
        // Not a Snapdragon here, so no NPU.
        assertEquals(listOf(ModelBackend.CPU, ModelBackend.GPU), BackendSettings.backendsOf(model, flashStreaming = true))
        assertEquals(25, BackendSettings.maxGpuLayers(model, ModelBackend.GPU, true, 8192))
        assertEquals(25, BackendSettings.maxGpuLayers(model.copy(hexagon = true), ModelBackend.NPU, true, 8192))
    }

    @Test
    fun `a model of OpenSleep's own that LLM Hub has downloaded is not listed twice`() {
        val gemma = LLMModel("Gemma-4 E2B", "/llmhub-shared/Gemma-4%20E2B/gemma-4-E2B-it.litertlm", "litertlm")
        val imported = gemma.copy(name = "Mine", path = "/llmhub-shared/Mine/gemma-4-E4B-it.litertlm", source = "Custom")
        val lfm3 = LLMModel("LFM3 1.7B (Q4_0)", "/llmhub-shared/LFM3%201.7B%20(Q4_0)/LFM3-1.7B-QAD-Q4_0.gguf", "gguf")
        val hub = LlmHubState.Ready(listOf(gemma, granite, imported, lfm3))
        assertEquals(gemma, hub.copyOf(ModelVariant.E2B))
        assertNull(hub.copyOf(ModelVariant.E4B))
        assertEquals(lfm3, hub.copyOf(ModelVariant.LFM3))
        assertEquals(listOf(granite, imported), hub.others)
    }
}
