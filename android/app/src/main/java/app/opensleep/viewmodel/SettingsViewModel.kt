package app.opensleep.viewmodel

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.opensleep.domain.BackendSettings
import app.opensleep.domain.ChatModel
import app.opensleep.domain.DownloadStatus
import app.opensleep.domain.GeminiNanoModel
import app.opensleep.domain.LlmHubModels
import app.opensleep.domain.LlmHubState
import app.opensleep.domain.ModelDownloadManager
import app.opensleep.domain.ModelVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsViewModel(
    application: Application,
    private val downloadManager: ModelDownloadManager,
    private val llmHub: LlmHubModels
) : AndroidViewModel(application) {

    val downloadStatus = downloadManager.downloadStatus
    val activeModel = downloadManager.activeModel
    /** LLM Hub's downloaded models; see [refreshModels]. */
    val llmHubState = llmHub.state
    private val geminiNano = GeminiNanoModel(application, viewModelScope)
    val geminiNanoStatus = geminiNano.status
    val contextWindowSizes = downloadManager.contextWindowSizes
    val useGpu = downloadManager.useGpu
    val backendSettings = downloadManager.backendSettings

    private val sharedPrefs = application.getSharedPreferences("opensleep_settings", Context.MODE_PRIVATE)

    private val _currentLanguage = MutableStateFlow(getPersistedLanguage())
    val currentLanguage = _currentLanguage.asStateFlow()

    private val _trackingMode = MutableStateFlow(getPersistedTrackingMode())
    val trackingMode = _trackingMode.asStateFlow()

    init {
        // Apply the persisted locale on launch
        applyLocale(getPersistedLanguage())
    }

    fun setTrackingMode(mode: app.opensleep.domain.TrackingSensorMode) {
        _trackingMode.value = mode
        sharedPrefs.edit().putString("tracking_sensor_mode", mode.key).apply()
    }

    private fun getPersistedTrackingMode(): app.opensleep.domain.TrackingSensorMode {
        val key = sharedPrefs.getString("tracking_sensor_mode", app.opensleep.domain.TrackingSensorMode.ACCELEROMETER.key)
        return app.opensleep.domain.TrackingSensorMode.fromKey(key)
    }

    fun downloadModel(variant: ModelVariant) {
        viewModelScope.launch {
            downloadManager.downloadModel(variant)
        }
    }

    fun pauseDownload(variant: ModelVariant) {
        downloadManager.pauseModelDownload(variant)
    }

    fun cancelDownload(variant: ModelVariant) {
        downloadManager.cancelModelDownload(variant)
    }

    fun deleteModel(variant: ModelVariant) {
        downloadManager.deleteModel(variant)
        val inLlmHub = (llmHubState.value as? LlmHubState.Ready)?.copyOf(variant) != null
        if (activeModel.value == ChatModel.Downloaded(variant) && !inLlmHub) {
            downloadManager.setActiveModel(null)
        }
    }

    fun setActiveModel(model: ChatModel) {
        downloadManager.setActiveModel(model)
    }

    fun setContextWindowSize(model: ChatModel, size: Int) {
        downloadManager.setContextWindowSize(model, size)
    }

    fun setBackendSettings(model: ChatModel, settings: BackendSettings) {
        downloadManager.setBackendSettings(model, settings)
    }

    /** Reads LLM Hub's models and Gemini Nano's status again; both can change outside OpenSleep. */
    fun refreshModels() {
        viewModelScope.launch { llmHub.refresh() }
        geminiNano.refresh()
    }

    fun downloadGeminiNano() = geminiNano.download()

    fun setUseGpu(value: Boolean) {
        downloadManager.setUseGpu(value)
    }

    fun setLanguage(languageTag: String) {
        sharedPrefs.edit().putString("language_tag", languageTag).apply()
        _currentLanguage.value = languageTag
        applyLocale(languageTag)
    }

    private fun getPersistedLanguage(): String {
        // toLanguageTag() normalizes legacy codes (iw -> he, in -> id) so they match the picker tags.
        return sharedPrefs.getString("language_tag", null) ?: Locale.getDefault().toLanguageTag().substringBefore('-')
    }

    private fun applyLocale(languageTag: String) {
        val context = getApplication<Application>().applicationContext
        val locale = Locale.forLanguageTag(languageTag)
        Locale.setDefault(locale)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(Context.LOCALE_SERVICE) as? LocaleManager
            localeManager?.applicationLocales = LocaleList.forLanguageTags(languageTag)
        } else {
            val resources = context.resources
            val config = resources.configuration
            config.setLocale(locale)
            resources.updateConfiguration(config, resources.displayMetrics)
        }
    }
}
