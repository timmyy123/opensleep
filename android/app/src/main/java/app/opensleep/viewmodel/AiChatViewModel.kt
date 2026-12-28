package app.opensleep.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.opensleep.data.local.ChatMessage
import app.opensleep.data.local.ChatRole
import app.opensleep.data.local.SleepSession
import app.opensleep.data.repository.ChatRepository
import app.opensleep.data.repository.SleepRepository
import app.opensleep.domain.ChatEngine
import app.opensleep.domain.ChatModel
import app.opensleep.domain.LiteRtState
import app.opensleep.domain.ModelDownloadManager
import app.opensleep.domain.ModelVariant
import app.opensleep.domain.ReplyFilter
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class AiChatViewModel(
    private val chatRepository: ChatRepository,
    private val sleepRepository: SleepRepository,
    private val chatEngine: ChatEngine,
    private val downloadManager: ModelDownloadManager
) : ViewModel() {

    private val chatSessionId = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    val messages: StateFlow<List<ChatMessage>> = chatRepository.getMessages(chatSessionId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _modelState = MutableStateFlow<LiteRtState>(LiteRtState.Unloaded)
    val modelState: StateFlow<LiteRtState> = _modelState.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    val activeModel: StateFlow<ChatModel?> = downloadManager.activeModel

    /** The last message got no answer because its model did not load. */
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    fun isModelDownloaded(variant: ModelVariant) = downloadManager.isModelDownloaded(variant)

    fun downloadModel(variant: ModelVariant) = downloadManager.downloadModel(variant)

    fun clearChat() {
        viewModelScope.launch {
            chatRepository.clearSession(chatSessionId)
        }
    }

    fun sendMessage(text: String) {
        if (text.isBlank() || _isGenerating.value) return
        _isGenerating.value = true
        viewModelScope.launch {
            val model = activeModel.value ?: chatEngine.defaultModel()
            if (model == null) {
                _isGenerating.value = false
                return@launch
            }
            // Save user message immediately so it shows up in UI
            chatRepository.addMessage(chatSessionId, ChatRole.USER, text)

            _streamingText.value = ""
            _loadFailed.value = false

            if (!chatEngine.isLoaded(model)) {
                _modelState.value = LiteRtState.Loading
                _modelState.value = chatEngine.load(model)
                if (_modelState.value is LiteRtState.Error) {
                    _loadFailed.value = true
                    _isGenerating.value = false
                    return@launch
                }
            }

            // Build system prompt with sleep context
            val systemPrompt = buildSystemPrompt()

            // Build conversation history for context respecting selected context size & response headroom
            val contextSize = downloadManager.contextSize(model)
            val headroom = maxOf(512, contextSize / 4)
            val maxInputTokens = contextSize - headroom

            fun estimateTokens(t: String): Int = t.length / 4

            val systemPromptTokens = estimateTokens(systemPrompt)
            val newMsgTokens = estimateTokens(text)
            var availableHistoryTokens = maxInputTokens - systemPromptTokens - newMsgTokens
            if (availableHistoryTokens < 0) {
                availableHistoryTokens = 256
            }

            val prunedHistory = mutableListOf<Pair<String, String>>()
            var accumulatedTokens = 0

            val allRaw = messages.value.map { msg ->
                Pair(if (msg.role == ChatRole.USER) "user" else "assistant", msg.content)
            }
            val rawHistory = if (allRaw.isNotEmpty() && allRaw.last().second == text) {
                allRaw.dropLast(1)
            } else {
                allRaw
            }

            // Iterate backwards (newest to oldest)
            for (i in rawHistory.indices.reversed()) {
                val item = rawHistory[i]
                val itemTokens = estimateTokens(item.second)
                if (accumulatedTokens + itemTokens <= availableHistoryTokens) {
                    prunedHistory.add(0, item) // Prepend to keep chronological order
                    accumulatedTokens += itemTokens
                } else {
                    break
                }
            }

            val reply = ReplyFilter()
            var error: String? = null
            chatEngine.reply(prunedHistory, text, systemPrompt)
                .catch { e -> error = "[Error: ${e.message}]" }
                .collect { chunk -> _streamingText.value = reply.add(chunk) }

            // Save full assistant response
            val fullResponse = error ?: reply.finish()
            if (fullResponse.isNotBlank()) {
                chatRepository.addMessage(chatSessionId, ChatRole.ASSISTANT, fullResponse)
            }
            _streamingText.value = ""
            _isGenerating.value = false
        }
    }

    private suspend fun buildSystemPrompt(): String {
        val recentSessions = sleepRepository.getRecentSessions()
        val sleepContext = if (recentSessions.isEmpty()) {
            "The user has no recorded sleep data yet."
        } else {
            val sb = StringBuilder("User's recent sleep data:\n")
            recentSessions.take(3).forEach { session ->
                if (session.endTimeMs != null) {
                    val hours = TimeUnit.MILLISECONDS.toHours(session.durationMs())
                    val minutes = TimeUnit.MILLISECONDS.toMinutes(session.durationMs()) % 60
                    val stages = session.stageDurations()
                    val fmt = SimpleDateFormat("EEE, MMM d", Locale.US)
                    sb.append(
                        "- ${fmt.format(Date(session.startTimeMs))}: " +
                        "${hours}h ${minutes}m total sleep | " +
                        "Deep: ${TimeUnit.MILLISECONDS.toMinutes(stages[app.opensleep.data.local.SleepStageType.DEEP] ?: 0)}m | " +
                        "REM: ${TimeUnit.MILLISECONDS.toMinutes(stages[app.opensleep.data.local.SleepStageType.REM] ?: 0)}m | " +
                        "Light: ${TimeUnit.MILLISECONDS.toMinutes(stages[app.opensleep.data.local.SleepStageType.LIGHT] ?: 0)}m | " +
                        "Awake: ${TimeUnit.MILLISECONDS.toMinutes(stages[app.opensleep.data.local.SleepStageType.AWAKE] ?: 0)}m\n"
                    )
                }
            }
            sb.toString()
        }

        return """You are a knowledgeable, empathetic sleep coach assistant built into the OpenSleep app. 
You help users understand and improve their sleep based on their actual tracked data.
Keep responses concise and practical. Do not recommend seeing a doctor unless truly necessary.
Today's date: ${SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.US).format(Date())}

$sleepContext"""
    }
}
