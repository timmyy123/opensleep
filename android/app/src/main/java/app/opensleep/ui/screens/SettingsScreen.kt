package app.opensleep.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.opensleep.R
import app.opensleep.domain.BackendSettings
import app.opensleep.domain.ChatModel
import app.opensleep.domain.DownloadStatus
import app.opensleep.domain.GeminiNanoModel
import app.opensleep.domain.LlmHubModels
import app.opensleep.domain.LlmHubState
import app.opensleep.domain.ModelBackend
import app.opensleep.domain.ModelDownloadManager
import app.opensleep.domain.ModelVariant
import app.opensleep.ui.components.GlassCard
import app.opensleep.ui.theme.*
import app.opensleep.viewmodel.BillingViewModel
import app.opensleep.viewmodel.SettingsViewModel
import com.llmhub.llmhub.data.LLMModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    billingVm: BillingViewModel
) {
    val isPremium by billingVm.isPremium.collectAsState()
    var showPaywallDialog by remember { mutableStateOf(false) }
    val downloadStatus by viewModel.downloadStatus.collectAsState()
    val activeModel by viewModel.activeModel.collectAsState()
    val geminiNanoStatus by viewModel.geminiNanoStatus.collectAsState()
    val llmHubState by viewModel.llmHubState.collectAsState()

    // The user may come back from downloading or deleting a model in LLM Hub.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshModels()
        onPauseOrDispose { }
    }
    val currentLanguage by viewModel.currentLanguage.collectAsState()

    val languages = listOf(
        "en" to "English",
        "pt" to "Português",
        "es" to "Español",
        "de" to "Deutsch",
        "fr" to "Français",
        "it" to "Italiano",
        "nl" to "Nederlands",
        "sv" to "Svenska",
        "da" to "Dansk",
        "nb" to "Norsk bokmål",
        "pl" to "Polski",
        "tr" to "Türkçe",
        "ru" to "Русский",
        "uk" to "Українська",
        "ar" to "العربية",
        "he" to "עברית",
        "hi" to "हिन्दी",
        "th" to "ไทย",
        "id" to "Bahasa Indonesia",
        "vi" to "Tiếng Việt",
        "ja" to "日本語",
        "ko" to "한국어"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NavyDeep)
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
        Spacer(Modifier.height(24.dp))

        // Title
        Text(
            text = stringResource(R.string.menu_settings),
            style = MaterialTheme.typography.headlineMedium.copy(
                color = IndigoLight,
                fontWeight = FontWeight.Bold
            )
        )

        Spacer(Modifier.height(24.dp))

        // Language Section
        Text(
            text = stringResource(R.string.section_language),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        var expanded by remember { mutableStateOf(false) }
        val currentLangName = languages.find { (tag, _) -> currentLanguage == tag || (currentLanguage.startsWith(tag) && tag != "en") }?.second ?: "English"

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = currentLangName,
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(
                    unfocusedBorderColor = IndigoLight.copy(alpha = 0.5f),
                    focusedBorderColor = IndigoLight,
                    unfocusedTextColor = TextPrimary,
                    focusedTextColor = TextPrimary,
                    unfocusedTrailingIconColor = IndigoLight,
                    focusedTrailingIconColor = IndigoLight
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().menuAnchor()
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(NavyDeep)
            ) {
                languages.forEach { (tag, name) ->
                    DropdownMenuItem(
                        text = { Text(name, color = TextPrimary) },
                        onClick = {
                            viewModel.setLanguage(tag)
                            expanded = false
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding
                    )
                }
            }
        }

        Spacer(Modifier.height(32.dp))

        // Tracking Sensor Section
        Text(
            text = stringResource(R.string.section_sensor),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        val trackingMode by viewModel.trackingMode.collectAsState()

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FilterChip(
                        selected = trackingMode == app.opensleep.domain.TrackingSensorMode.SONAR,
                        onClick = { viewModel.setTrackingMode(app.opensleep.domain.TrackingSensorMode.SONAR) },
                        label = { Text(stringResource(R.string.sensor_sonar)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = IndigoAccent,
                            selectedLabelColor = Color.White,
                            containerColor = NavySurface,
                            labelColor = TextSecondary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = trackingMode == app.opensleep.domain.TrackingSensorMode.ACCELEROMETER,
                        onClick = { viewModel.setTrackingMode(app.opensleep.domain.TrackingSensorMode.ACCELEROMETER) },
                        label = { Text(stringResource(R.string.sensor_accelerometer)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = IndigoAccent,
                            selectedLabelColor = Color.White,
                            containerColor = NavySurface,
                            labelColor = TextSecondary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (trackingMode == app.opensleep.domain.TrackingSensorMode.SONAR)
                            R.string.sensor_sonar_desc
                        else
                            R.string.sensor_accelerometer_desc
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        Spacer(Modifier.height(32.dp))

        // AI Settings Section
        Text(
            text = stringResource(R.string.section_ai_settings),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        val useGpu by viewModel.useGpu.collectAsState()

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp, horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.setting_use_gpu),
                        style = MaterialTheme.typography.bodyLarge,
                        color = TextPrimary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.setting_use_gpu_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = useGpu,
                    onCheckedChange = { viewModel.setUseGpu(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = IndigoAccent,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = SurfaceVariant
                    )
                )
            }
        }

        Spacer(Modifier.height(32.dp))

        // Membership Section
        Text(
            text = stringResource(R.string.section_membership),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = if (isPremium) Color(0xFF22C55E).copy(alpha = 0.2f) else IndigoAccent.copy(alpha = 0.2f),
                        shape = androidx.compose.foundation.shape.CircleShape,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isPremium) {
                                Icon(
                                    imageVector = Icons.Default.Verified,
                                    contentDescription = null,
                                    tint = Color(0xFF4ADE80),
                                    modifier = Modifier.size(22.dp)
                                )
                            } else {
                                Image(
                                    painter = painterResource(R.drawable.logo_icon),
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(14.dp))

                    Column {
                        Text(
                            text = stringResource(if (isPremium) R.string.paywall_premium_active else R.string.paywall_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(if (isPremium) R.string.paywall_lifetime_active_desc else R.string.paywall_upgrade_now),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }

                if (!isPremium) {
                    Button(
                        onClick = { showPaywallDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = IndigoAccent),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.paywall_unlock_button),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(32.dp))

        // Downloads Section
        Text(
            text = stringResource(R.string.section_models),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        val contextWindowSizes by viewModel.contextWindowSizes.collectAsState()
        val backendSettings by viewModel.backendSettings.collectAsState()
        val hub = llmHubState

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ModelVariant.entries.filter { it.runsHere }.forEach { variant ->
                val status = downloadStatus[variant] ?: DownloadStatus(DownloadStatus.State.IDLE)
                val model = ChatModel.Downloaded(variant)
                val contextSize = contextWindowSizes[model.key] ?: ModelDownloadManager.DEFAULT_CONTEXT_SIZE
                ModelDownloadCard(
                    variant = variant,
                    status = status,
                    inLlmHub = (hub as? LlmHubState.Ready)?.copyOf(variant) != null,
                    contextWindowSize = contextSize,
                    settings = backendSettings[model.key] ?: BackendSettings(),
                    isActive = activeModel == model,
                    onSelect = { viewModel.setActiveModel(model) },
                    onDownload = {
                        if (isPremium) {
                            viewModel.downloadModel(variant)
                        } else {
                            showPaywallDialog = true
                        }
                    },
                    onPause = { viewModel.pauseDownload(variant) },
                    onCancel = { viewModel.cancelDownload(variant) },
                    onDelete = { viewModel.deleteModel(variant) },
                    onContextWindowSizeChange = { viewModel.setContextWindowSize(model, it) },
                    onSettingsChange = { viewModel.setBackendSettings(model, it) }
                )
            }
            if (geminiNanoStatus != GeminiNanoModel.Status.UNSUPPORTED) {
                GeminiNanoCard(
                    status = geminiNanoStatus,
                    isActive = activeModel == ChatModel.Nano,
                    onSelect = { viewModel.setActiveModel(ChatModel.Nano) },
                    onDownload = { if (isPremium) viewModel.downloadGeminiNano() else showPaywallDialog = true }
                )
            }
        }

        // LLM Hub's models, when LLM Hub is on this phone
        val hubModels = (hub as? LlmHubState.Ready)?.others.orEmpty()
        val onlyOwn = hub is LlmHubState.Ready && hub.models.isNotEmpty() && hubModels.isEmpty()
        if (hub == LlmHubState.Missing) {
            if (LlmHubModels.STORE_LISTING_PUBLIC) {
                Spacer(Modifier.height(16.dp))
                LlmHubLink()
            }
        } else if (hub != LlmHubState.Unavailable && !onlyOwn) {
            Spacer(Modifier.height(32.dp))
            Text(
                text = stringResource(R.string.section_llmhub_models),
                style = MaterialTheme.typography.titleMedium,
                color = IndigoLight
            )
            Text(
                text = stringResource(
                    when {
                        hub !is LlmHubState.Ready -> R.string.llmhub_needs_update
                        hub.models.isEmpty() -> R.string.llmhub_no_models
                        else -> R.string.llmhub_models_desc
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
            )
            if (hubModels.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    hubModels.forEach { shared ->
                        val model = ChatModel.Shared(shared.name)
                        SharedModelCard(
                            model = shared,
                            contextWindowSize = contextWindowSizes[model.key] ?: ModelDownloadManager.DEFAULT_CONTEXT_SIZE,
                            settings = backendSettings[model.key] ?: BackendSettings(),
                            isActive = activeModel == model,
                            onSelect = { viewModel.setActiveModel(model) },
                            onContextWindowSizeChange = { viewModel.setContextWindowSize(model, it) },
                            onSettingsChange = { viewModel.setBackendSettings(model, it) }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(48.dp))

        // About & Privacy Section
        Text(
            text = stringResource(R.string.section_about),
            style = MaterialTheme.typography.titleMedium,
            color = IndigoLight,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        var showPrivacyDialog by remember { mutableStateOf(false) }
        val context = androidx.compose.ui.platform.LocalContext.current

        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
                // Privacy Dialog Trigger
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showPrivacyDialog = true }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = IndigoLight)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.privacy_tos),
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary
                        )
                    }
                    Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = TextTertiary)
                }

                Divider(color = IndigoLight.copy(alpha = 0.2f), modifier = Modifier.padding(vertical = 4.dp))

                // GitHub Link
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/timmyy123/opensleep"))
                            context.startActivity(intent)
                        }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Star, contentDescription = null, tint = IndigoLight)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.github_repo),
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary
                        )
                    }
                    Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = TextTertiary)
                }
            }
        }

        if (showPrivacyDialog) {
            AlertDialog(
                onDismissRequest = { showPrivacyDialog = false },
                title = { Text(stringResource(R.string.privacy_title), fontWeight = FontWeight.Bold) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            text = stringResource(R.string.privacy_body),
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = TextPrimary
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showPrivacyDialog = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }

        if (showPaywallDialog) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showPaywallDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                PaywallScreen(
                    billingVm = billingVm,
                    onDismiss = { showPaywallDialog = false }
                )
            }
        }

        Spacer(Modifier.height(48.dp))
    }
}



/** One of OpenSleep's own models. [inLlmHub]: LLM Hub has the same file, which is used until OpenSleep has its own. */
@Composable
fun ModelDownloadCard(
    variant: ModelVariant,
    status: DownloadStatus,
    inLlmHub: Boolean,
    contextWindowSize: Int,
    settings: BackendSettings,
    isActive: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onContextWindowSizeChange: (Int) -> Unit,
    onSettingsChange: (BackendSettings) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val fromLlmHub = inLlmHub && (status.state == DownloadStatus.State.IDLE || status.state == DownloadStatus.State.FAILED)
    val state = if (fromLlmHub) DownloadStatus.State.DONE else status.state

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = state == DownloadStatus.State.DONE) { expanded = !expanded }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = variant.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.model_size, "%.1f".format(variant.sizeGB)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }

                Spacer(Modifier.width(8.dp))

                // Actions based on state
                when (state) {
                    DownloadStatus.State.IDLE -> {
                        Button(
                            onClick = onDownload,
                            colors = ButtonDefaults.buttonColors(containerColor = IndigoAccent)
                        ) {
                            Text(stringResource(R.string.download_model), color = TextPrimary)
                        }
                    }
                    DownloadStatus.State.DOWNLOADING -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = onPause) {
                                Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.cd_pause), tint = IndigoLight)
                            }
                            IconButton(onClick = onCancel) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel), tint = Color.Red)
                            }
                        }
                    }
                    DownloadStatus.State.PAUSED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = onDownload) {
                                Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.cd_resume), tint = IndigoLight)
                            }
                            IconButton(onClick = onCancel) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel), tint = Color.Red)
                            }
                        }
                    }
                    DownloadStatus.State.DONE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SelectModelButton(isActive, onSelect)
                            // Only LLM Hub deletes its models.
                            if (!fromLlmHub) {
                                IconButton(onClick = onDelete) {
                                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_delete), tint = Color.Red)
                                }
                            }
                            Icon(
                                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = IndigoLight
                            )
                        }
                    }
                    DownloadStatus.State.FAILED -> {
                        Button(
                            onClick = onDownload,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                        ) {
                            Text(stringResource(R.string.retry), color = TextPrimary)
                        }
                    }
                }
            }

            // Realtime metrics progress details
            if (state == DownloadStatus.State.DOWNLOADING || state == DownloadStatus.State.PAUSED) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { status.progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = IndigoLight,
                    trackColor = Color.Gray.copy(alpha = 0.2f),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${formatSize(status.downloadedBytes)} / ${formatSize(status.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Text(
                        text = if (status.state == DownloadStatus.State.DOWNLOADING) {
                            formatSpeed(status.speedBytesPerSec)
                        } else {
                            stringResource(R.string.paused)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = if (status.state == DownloadStatus.State.DOWNLOADING) IndigoLight else TextSecondary
                    )
                }
            } else if (state == DownloadStatus.State.DONE) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = IndigoLight,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(if (fromLlmHub) R.string.llmhub_ready else R.string.ready_to_use),
                        style = MaterialTheme.typography.bodySmall,
                        color = IndigoLight
                    )
                }
                
                if (expanded) {
                    if (variant.isGguf) {
                        // Only what the model offers matters here, not where its file is.
                        val model = remember(variant) { variant.ggufModel(path = "") }
                        if (BackendSettings.backendsOf(model, settings.flashStreaming).size > 1) {
                            BackendOptions(model, contextWindowSize, settings, onSettingsChange)
                        }
                    }
                    ContextSizeSlider(contextWindowSize, 8192, onContextWindowSizeChange)
                }
            }
        }
    }
}

/** The context size setting inside an opened model card, up to [limit] tokens. */
@Composable
private fun ContextSizeSlider(contextWindowSize: Int, limit: Int, onChange: (Int) -> Unit) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = IndigoLight.copy(alpha = 0.2f))
    Spacer(Modifier.height(16.dp))
    Text(
        text = stringResource(R.string.setting_context_size),
        style = MaterialTheme.typography.titleSmall,
        color = IndigoLight
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.tokens_count, contextWindowSize.coerceAtMost(limit)),
        style = MaterialTheme.typography.bodyMedium,
        color = TextPrimary
    )
    Slider(
        value = contextWindowSize.coerceAtMost(limit).toFloat(),
        onValueChange = { onChange(it.toInt()) },
        valueRange = 2048f..limit.toFloat(),
        steps = ((limit - 2048) / 1024 - 1).coerceAtLeast(0),
        colors = SliderDefaults.colors(
            thumbColor = IndigoLight,
            activeTrackColor = IndigoAccent,
            inactiveTrackColor = SurfaceVariant
        )
    )
}

/** "Active", or the button that makes a model the active one. */
@Composable
private fun SelectModelButton(isActive: Boolean, onSelect: () -> Unit) {
    if (isActive) {
        Text(stringResource(R.string.active_model), color = IndigoLight, style = MaterialTheme.typography.labelLarge)
    } else {
        Button(onClick = onSelect, colors = ButtonDefaults.buttonColors(containerColor = IndigoAccent)) {
            Text(stringResource(R.string.select), color = TextPrimary)
        }
    }
}

/** The page to get LLM Hub from: a plain link, since OpenSleep needs nothing from it. */
@Composable
private fun LlmHubLink() {
    val context = androidx.compose.ui.platform.LocalContext.current
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val listing = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(LlmHubModels.STORE_LISTING))
                try {
                    context.startActivity(android.content.Intent(listing).setPackage("com.android.vending"))
                } catch (_: android.content.ActivityNotFoundException) {
                    // A phone without Google Play opens the page in the browser.
                    runCatching { context.startActivity(listing) }
                }
            }
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.llmhub_get),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Text(
                    text = stringResource(R.string.llmhub_get_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = TextTertiary)
        }
    }
}

/** LLM Hub's backend choice, "GPU layers" and "Flash streaming", for its models and OpenSleep's own GGUF. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackendOptions(model: LLMModel, contextWindowSize: Int, settings: BackendSettings, onChange: (BackendSettings) -> Unit) {
    val backends = BackendSettings.backendsOf(model, settings.flashStreaming)
    val backend = settings.backendFor(model)

    @Composable
    fun name(backend: ModelBackend) = stringResource(
        when (backend) {
            ModelBackend.CPU -> R.string.backend_cpu
            ModelBackend.GPU -> R.string.backend_gpu
            ModelBackend.NPU -> R.string.backend_npu
        }
    )

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = IndigoLight.copy(alpha = 0.2f))
    if (backends.size > 1) {
        var open by remember { mutableStateOf(false) }
        Spacer(Modifier.height(16.dp))
        ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }, modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = name(backend),
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.select_backend)) },
                supportingText = if (backend == ModelBackend.NPU) {
                    { Text(stringResource(R.string.npu_large_model_hint), color = TextSecondary) }
                } else null,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
                colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(
                    unfocusedBorderColor = IndigoLight.copy(alpha = 0.5f),
                    focusedBorderColor = IndigoLight,
                    unfocusedTextColor = TextPrimary,
                    focusedTextColor = TextPrimary,
                    unfocusedLabelColor = IndigoLight,
                    focusedLabelColor = IndigoLight,
                    unfocusedTrailingIconColor = IndigoLight,
                    focusedTrailingIconColor = IndigoLight
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().menuAnchor()
            )
            ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                backends.forEach { choice ->
                    DropdownMenuItem(
                        text = { Text(name(choice)) },
                        onClick = {
                            onChange(settings.copy(backend = choice))
                            open = false
                        }
                    )
                }
            }
        }
    }
    val maxLayers = BackendSettings.maxGpuLayers(model, backend, settings.flashStreaming, contextWindowSize)
    if (maxLayers > 0) {
        val layers = (settings.gpuLayers ?: maxLayers).coerceAtMost(maxLayers)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.gpu_layers_label, layers), style = MaterialTheme.typography.titleSmall, color = IndigoLight)
        Slider(
            value = layers.toFloat(),
            // The full position stays "as many as fit", also with another context size or backend.
            onValueChange = { value -> onChange(settings.copy(gpuLayers = value.toInt().takeIf { it < maxLayers })) },
            valueRange = 0f..maxLayers.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = IndigoLight,
                activeTrackColor = IndigoAccent,
                inactiveTrackColor = SurfaceVariant
            )
        )
    }
    if (model.isMoe) {
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(stringResource(R.string.flash_streaming_title), style = MaterialTheme.typography.titleSmall, color = IndigoLight)
                Text(stringResource(R.string.flash_streaming_hint), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            Switch(
                checked = settings.flashStreaming,
                onCheckedChange = { onChange(settings.copy(flashStreaming = it)) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = IndigoAccent,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = SurfaceVariant
                )
            )
        }
    }
}

/** A model of LLM Hub's: select it and set how it runs here; downloading and deleting it is LLM Hub's. */
@Composable
private fun SharedModelCard(
    model: LLMModel,
    contextWindowSize: Int,
    settings: BackendSettings,
    isActive: Boolean,
    onSelect: () -> Unit,
    onContextWindowSizeChange: (Int) -> Unit,
    onSettingsChange: (BackendSettings) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val contextLimit = model.contextWindowSize.coerceAtMost(8192)
    // An NPU build has its context size built in.
    val hasContextSetting = !model.npu && contextLimit > 2048
    val hasBackendOptions = model.isMoe || BackendSettings.backendsOf(model, settings.flashStreaming).size > 1
    val hasSettings = hasContextSetting || hasBackendOptions

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = hasSettings) { expanded = !expanded }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.model_size, "%.1f".format(model.sizeBytes / 1e9)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                SelectModelButton(isActive, onSelect)
                if (hasSettings) {
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = IndigoLight
                    )
                }
            }
            if (expanded && hasBackendOptions) {
                BackendOptions(model, contextWindowSize.coerceAtMost(contextLimit), settings, onSettingsChange)
            }
            if (expanded && hasContextSetting) {
                ContextSizeSlider(contextWindowSize, contextLimit, onContextWindowSizeChange)
            }
        }
    }
}

/** Gemini Nano, where the phone has it. The system downloads it and keeps it for every app. */
@Composable
private fun GeminiNanoCard(
    status: GeminiNanoModel.Status,
    isActive: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ChatModel.Nano.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Text(
                    text = stringResource(
                        if (status == GeminiNanoModel.Status.READY) R.string.gemini_nano_ready_desc else R.string.gemini_nano_download_desc
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
            Spacer(Modifier.width(8.dp))
            when (status) {
                GeminiNanoModel.Status.READY -> SelectModelButton(isActive, onSelect)
                GeminiNanoModel.Status.DOWNLOADING ->
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = IndigoLight, strokeWidth = 2.dp)
                else -> Button(onClick = onDownload, colors = ButtonDefaults.buttonColors(containerColor = IndigoAccent)) {
                    Text(stringResource(R.string.download_model), color = TextPrimary)
                }
            }
        }
    }
}

private fun formatSpeed(bytesPerSec: Double): String {
    return when {
        bytesPerSec >= 1024 * 1024 -> "%.1f MB/s".format(bytesPerSec / (1024 * 1024))
        bytesPerSec >= 1024 -> "%.1f KB/s".format(bytesPerSec / 1024)
        else -> "%.0f B/s".format(bytesPerSec)
    }
}

private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 0.1 -> "%.2f GB".format(gb)
        mb >= 0.1 -> "%.1f MB".format(mb)
        else -> "%.1f KB".format(kb)
    }
}
