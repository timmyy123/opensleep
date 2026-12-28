package app.opensleep.domain

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.Keep

/**
 * Lets the engines open a model that stays inside LLM Hub. They take a file path only, so a shared model gets a made-up
 * path under [PREFIX]; the native library (cpp/shared_files.c) sees the engines open it and asks [openFd] for a
 * read-only descriptor from LLM Hub. No copy is made and nothing can be written.
 */
object SharedModelFiles {
    private const val TAG = "SharedModelFiles"

    /** As PREFIX in cpp/shared_files.c. */
    const val PREFIX = "/llmhub-shared/"

    private var context: Context? = null
    private var installed = false

    /** The path the engines open for a model of [LlmHubModels]. It ends in the real file name: LiteRT-LM names its cache by it. */
    fun pathOf(modelName: String, fileName: String): String = PREFIX + Uri.encode(modelName) + "/" + fileName

    /** The model name in a [pathOf] path, or null for any other path. */
    internal fun modelNameOf(path: String): String? =
        path.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.substringBefore('/')?.takeIf { it.isNotEmpty() }?.let(Uri::decode)

    /** Must run before an engine's native library is first loaded: the linker binds its file calls at that moment. */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        this.context = context.applicationContext
        System.loadLibrary("opensleep_sharedfiles")
        nativeInstall()
        installed = true
    }

    /** Called from shared_files.c on any thread: a new read-only descriptor the caller closes, or -1. */
    @Keep
    @Suppress("unused")
    fun openFd(path: String): Int = try {
        val context = context
        val name = modelNameOf(path)
        if (context == null || name == null) -1 else LlmHubModels.open(context, name)?.detachFd() ?: -1
    } catch (e: Exception) {
        Log.w(TAG, "LLM Hub did not open $path", e)
        -1
    }

    private external fun nativeInstall()
}
