package app.opensleep.domain

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.FeatureStatus
import com.llmhub.llmhub.data.GeminiNano
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Gemini Nano's place in the settings: whether this phone has it, and its system download. */
class GeminiNanoModel(private val context: Context, private val scope: CoroutineScope) {

    enum class Status { UNSUPPORTED, DOWNLOADABLE, DOWNLOADING, READY }

    private val _status = MutableStateFlow(Status.UNSUPPORTED)
    val status = _status.asStateFlow()

    private var downloading: Job? = null

    fun refresh() {
        if (downloading?.isActive == true) return
        scope.launch { _status.value = read() }
    }

    fun download() {
        if (downloading?.isActive == true) return
        downloading = scope.launch {
            _status.value = Status.DOWNLOADING
            try {
                // Ends when the system has finished or given up; the status then says which.
                GeminiNano.download()?.collect { }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("GeminiNanoModel", "Gemini Nano download failed", e)
            }
            _status.value = read()
        }
    }

    private suspend fun read(): Status = when (GeminiNano.status(context)) {
        FeatureStatus.AVAILABLE -> Status.READY
        FeatureStatus.DOWNLOADING -> Status.DOWNLOADING
        FeatureStatus.DOWNLOADABLE -> Status.DOWNLOADABLE
        else -> Status.UNSUPPORTED
    }
}
