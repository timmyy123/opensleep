package com.llmhub.llmhub.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** The chip checks LLM Hub's llama.cpp engine picks its GPU runtime with (from LLM Hub's DeviceInfo). */
object DeviceInfo {
    /** ggml's Vulkan backend needs a Vulkan 1.2 driver. */
    @Volatile var hasVulkan12 = true
        private set

    fun init(context: Context) {
        hasVulkan12 = context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x402000)
    }

    /** The chip's model name, such as SM8550 or Tensor G6. */
    fun getDeviceSoc(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "UNKNOWN"

    /**
     * Tensor G5 and later, which have PowerVR GPUs. ggml's Vulkan backend returns noise there (Whisper on the
     * Pixel 10 and Pixel 11) or never finishes a reply (a GGUF LLM on the Pixel 11 produced no token in 25 minutes).
     */
    fun isTensorPowerVr(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val generation = TENSOR_GENERATION.matchEntire(Build.SOC_MODEL.trim())?.groupValues?.get(1)?.toIntOrNull()
        return generation != null && generation >= 5
    }

    private val TENSOR_GENERATION = Regex("""Tensor G(\d+)""", RegexOption.IGNORE_CASE)

    /** Snapdragon (Adreno) devices, where ggml's Vulkan backend is not usable. */
    fun isSnapdragon(): Boolean {
        // Null-safe: the Build fields are null off-device (JVM unit tests that build the catalog).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            Build.SOC_MANUFACTURER.orEmpty().contains("qualcomm", ignoreCase = true)
        ) return true
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        return listOf(soc, Build.HARDWARE.orEmpty(), Build.BOARD.orEmpty()).any { identifier ->
            identifier.startsWith("SM", ignoreCase = true) ||
                identifier.startsWith("SDM", ignoreCase = true) ||
                identifier.startsWith("MSM", ignoreCase = true) ||
                identifier.startsWith("QCS", ignoreCase = true) ||
                identifier.startsWith("QCM", ignoreCase = true) ||
                identifier.contains("qcom", ignoreCase = true) ||
                identifier.contains("qualcomm", ignoreCase = true)
        }
    }

    /**
     * llama.cpp Vulkan is unusable on Adreno drivers (Snapdragon uses OpenCL), on drivers below
     * Vulkan 1.2 and on the PowerVR GPUs of Tensor G5 and later, so the setting is hidden there.
     * Whisper (whisper.cpp) follows the same rule for its GPU option.
     */
    fun isLlamaCppVulkanBlocked(): Boolean = isSnapdragon() || !hasVulkan12 || isTensorPowerVr()

    /**
     * Whether a GGUF model gets the GPU option: not on Snapdragons without ILRCPC (888, 870, 855 and older), which the
     * Snapdragon llama.cpp runtime needs.
     */
    fun offersGgufGpu(): Boolean = !isSnapdragon() || hasIlrcpc

    private val hasIlrcpc: Boolean by lazy {
        runCatching {
            java.io.File("/proc/cpuinfo").readLines()
                .filter { it.startsWith("Features") }
                .any { line -> line.substringAfter(':').split(' ').any { it == "ilrcpc" } }
        }.getOrDefault(false)
    }

    /** Snapdragons with a Hexagon v73 or newer NPU, which llama.cpp's Hexagon kernels are built for. */
    fun isLlamaCppHexagonSupported(): Boolean = getDeviceSoc().uppercase() in HEXAGON_SOCS

    private val HEXAGON_SOCS = setOf(
        // Flagships: 8 Gen 2 and newer.
        "SM8550", "SM8550P", "QCS8550", "QCM8550",
        "SM8650", "SM8650P", "SM8750", "SM8750P",
        "SM8845", "SM8850", "SM8850P", "SM8950", "SM8975",
        // The others of those generations: 8s Gen 3, 7+ Gen 3, 7 Gen 3, 7s Gen 3 and 4, 6 Gen 4, 8s Gen 4, 7 Gen 4.
        "SM8635", "SM8635P", "SM7675", "SM7675P", "SM7550", "SM7550P", "SM7635", "SM7635P",
        "SM6650", "SM6650P", "SM8735", "SM8735P", "SM7750", "SM7750P",
    )
}
