import SwiftUI

struct SettingsView: View {
    @EnvironmentObject var tracker: SleepTrackerService
    @EnvironmentObject var storeKit: StoreKitManager
    @EnvironmentObject var appleCoach: AppleIntelligenceCoach
    @EnvironmentObject var llmHub: LlmHubModels
    @ObservedObject var downloadManager: ModelDownloadManager
    @AppStorage("app_language") private var selectedLanguage = "en"
    @State private var showPrivacySheet = false
    @State private var showPaywallSheet = false

    let languages = [
        ("en", "English"),
        ("pt", "Português"),
        ("es", "Español"),
        ("de", "Deutsch"),
        ("fr", "Français"),
        ("it", "Italiano"),
        ("nl", "Nederlands"),
        ("sv", "Svenska"),
        ("da", "Dansk"),
        ("nb", "Norsk bokmål"),
        ("pl", "Polski"),
        ("tr", "Türkçe"),
        ("ru", "Русский"),
        ("uk", "Українська"),
        ("ar", "العربية"),
        ("he", "עברית"),
        ("hi", "हिन्दी"),
        ("th", "ไทย"),
        ("id", "Bahasa Indonesia"),
        ("vi", "Tiếng Việt"),
        ("ja", "日本語"),
        ("ko", "한국어")
    ]

    var body: some View {
        ZStack {
            Color.navyDeep.ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    Text("menu_settings")
                        .font(.system(size: 28, weight: .bold))
                        .foregroundStyle(Color.indigoLight)
                        .padding(.top, 16)

                    // Language Section
                    VStack(alignment: .leading, spacing: 12) {
                        Text("section_language")
                            .font(AppTextStyle.titleLarge)
                            .foregroundStyle(Color.indigoLight)

                        GlassCard(padding: 12) {
                            Picker("section_language", selection: $selectedLanguage) {
                                ForEach(languages, id: \.0) { code, name in
                                    Text(name).tag(code)
                                }
                            }
                            .pickerStyle(.menu)
                            .tint(Color.indigoLight)
                        }
                    }

                    // Tracking Sensor Mode Section
                    VStack(alignment: .leading, spacing: 12) {
                        Text("section_sensor")
                            .font(AppTextStyle.titleLarge)
                            .foregroundStyle(Color.indigoLight)

                        GlassCard(padding: 14) {
                            VStack(alignment: .leading, spacing: 12) {
                                // iPhone Duo only: fall back to stacked options when the segment labels would truncate.
                                // Every other device keeps the original segmented picker.
                                if !DeviceKind.isIPhoneDuo {
                                    sensorPicker
                                } else {
                                ViewThatFits(in: .horizontal) {
                                    sensorPicker

                                    VStack(spacing: 8) {
                                        ForEach(TrackingSensorMode.allCases) { mode in
                                            let isSelected = tracker.trackingMode == mode
                                            Button {
                                                tracker.setTrackingMode(mode)
                                            } label: {
                                                HStack {
                                                    Text(mode.titleKey)
                                                        .font(AppTextStyle.bodyMedium)
                                                        .foregroundStyle(isSelected ? Color.textPrimary : Color.textSecondary)
                                                    Spacer()
                                                    if isSelected {
                                                        Image(systemName: "checkmark")
                                                            .font(.system(size: 14, weight: .bold))
                                                            .foregroundStyle(Color.indigoLight)
                                                    }
                                                }
                                                .padding(.horizontal, 12)
                                                .padding(.vertical, 10)
                                                .background(isSelected ? Color.indigoAccent.opacity(0.25) : Color.navyElevated)
                                                .clipShape(RoundedRectangle(cornerRadius: 10))
                                            }
                                            .buttonStyle(.plain)
                                        }
                                    }
                                }
                                }

                                HStack(spacing: 8) {
                                    Image(systemName: tracker.trackingMode == .sonar ? "wave.3.forward" : "bed.double.fill")
                                        .foregroundStyle(Color.indigoLight)
                                    Text(tracker.trackingMode.descKey)
                                        .font(AppTextStyle.bodySmall)
                                        .foregroundStyle(Color.textSecondary)
                                }
                                .padding(.top, 4)
                            }
                        }
                    }

                    // Membership Section
                    VStack(alignment: .leading, spacing: 12) {
                        Text("section_membership")
                            .font(AppTextStyle.titleLarge)
                            .foregroundStyle(Color.indigoLight)

                        GlassCard(padding: 16) {
                            // iPhone Duo only: move the button below the text when the row can't fit on one line.
                            if !DeviceKind.isIPhoneDuo {
                                membershipRow
                            } else {
                            ViewThatFits(in: .horizontal) {
                                membershipRow

                                VStack(alignment: .leading, spacing: 14) {
                                    HStack(spacing: 14) {
                                        membershipSummary
                                        Spacer(minLength: 0)
                                    }
                                    if !storeKit.isPremium {
                                        unlockButton(fullWidth: true)
                                    }
                                }
                            }
                            }
                        }
                    }

                    // Models Section
                    VStack(alignment: .leading, spacing: 12) {
                        Text("section_models")
                            .font(AppTextStyle.titleLarge)
                            .foregroundStyle(Color.indigoLight)

                        if appleCoach.isSupportedDevice {
                            AppleIntelligenceCard(downloadManager: downloadManager)
                        }

                        ForEach(ModelVariant.allCases) { variant in
                            let state = downloadManager.downloadStates[variant] ?? .idle
                            ModelDownloadCard(
                                variant: variant,
                                ownState: state,
                                llmHubCopy: llmHub.copy(of: variant),
                                downloadManager: downloadManager,
                                onRequirePremium: { showPaywallSheet = true }
                            )
                        }
                    }

                    // LLM Hub Models Section
                    if !llmHub.isInstalled {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("section_llmhub_models")
                                .font(AppTextStyle.titleLarge)
                                .foregroundStyle(Color.indigoLight)

                            Text("llmhub_get_desc")
                                .font(AppTextStyle.bodySmall)
                                .foregroundStyle(Color.textSecondary)

                            LlmHubCard()
                        }
                    } else if llmHub.models.isEmpty || !llmHub.others.isEmpty {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("section_llmhub_models")
                                .font(AppTextStyle.titleLarge)
                                .foregroundStyle(Color.indigoLight)

                            Text(llmHub.models.isEmpty ? "llmhub_no_models" : "llmhub_models_desc")
                                .font(AppTextStyle.bodySmall)
                                .foregroundStyle(Color.textSecondary)

                            ForEach(llmHub.others) { model in
                                SharedModelCard(model: model, downloadManager: downloadManager)
                            }
                        }
                    }

                    // About & Resources Section
                    VStack(alignment: .leading, spacing: 12) {
                        Text("section_about")
                            .font(AppTextStyle.titleLarge)
                            .foregroundStyle(Color.indigoLight)

                        GlassCard(padding: 16) {
                            VStack(alignment: .leading, spacing: 16) {
                                Button {
                                    showPrivacySheet = true
                                } label: {
                                    HStack {
                                        Image(systemName: "hand.raised.fill")
                                            .foregroundStyle(Color.indigoLight)
                                        Text("privacy_tos")
                                            .font(AppTextStyle.bodyMedium)
                                            .foregroundStyle(Color.textPrimary)
                                        Spacer()
                                        Image(systemName: "chevron.right")
                                            .foregroundStyle(Color.textTertiary)
                                    }
                                }
                                
                                Divider()
                                    .background(Color.indigoLight.opacity(0.3))
                                
                                Link(destination: URL(string: "https://github.com/timmyy123/opensleep")!) {
                                    HStack {
                                        Image(systemName: "safari.fill")
                                            .foregroundStyle(Color.indigoLight)
                                        Text("github_repo")
                                            .font(AppTextStyle.bodyMedium)
                                            .foregroundStyle(Color.textPrimary)
                                        Spacer()
                                        Image(systemName: "link")
                                            .foregroundStyle(Color.textTertiary)
                                    }
                                }
                            }
                        }
                    }

                    Spacer().frame(height: 32)
                }
                .padding(.horizontal, 20)
            }
            .scrollIndicators(.hidden)
            .scrollEdgeEffectStyle(.soft, for: .top)
            .onAppear {
                appleCoach.refreshAvailability()
                llmHub.refresh()
            }
            // Coming back from LLM Hub, where the user may have downloaded or deleted a model.
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)) { _ in
                llmHub.refresh()
            }
            .sheet(isPresented: $showPrivacySheet) {
                PrivacySheetView()
            }
            .sheet(isPresented: $showPaywallSheet) {
                PaywallView(isModal: true)
            }
        }
    }

    private var sensorPicker: some View {
        Picker("section_sensor", selection: Binding(
            get: { tracker.trackingMode },
            set: { tracker.setTrackingMode($0) }
        )) {
            Text("sensor_sonar").tag(TrackingSensorMode.sonar)
            Text("sensor_accelerometer").tag(TrackingSensorMode.accelerometer)
        }
        .pickerStyle(.segmented)
    }

    private var membershipRow: some View {
        HStack(spacing: 14) {
            membershipSummary
            Spacer()
            if !storeKit.isPremium {
                unlockButton(fullWidth: false)
            }
        }
    }

    private var membershipSummary: some View {
        HStack(spacing: 14) {
            ZStack {
                Circle()
                    .fill(storeKit.isPremium ? Color.greenAccent.opacity(0.18) : Color.indigoAccent.opacity(0.2))
                    .frame(width: 44, height: 44)
                if storeKit.isPremium {
                    Image(systemName: "checkmark.seal.fill")
                        .font(.system(size: 20))
                        .foregroundStyle(Color.greenAccent)
                } else {
                    Image(decorative: "LogoIcon")
                        .resizable()
                        .interpolation(.high)
                        .frame(width: 42, height: 42)
                }
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(storeKit.isPremium ? "paywall_premium_active" : "paywall_title")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(Color.textPrimary)

                Text(storeKit.isPremium ? "paywall_lifetime_active_desc" : "paywall_upgrade_now")
                    .font(AppTextStyle.bodySmall)
                    .foregroundStyle(Color.textSecondary)
            }
        }
    }

    private func unlockButton(fullWidth: Bool) -> some View {
        Button {
            showPaywallSheet = true
        } label: {
            Text("paywall_unlock_button")
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .padding(.vertical, fullWidth ? 10 : 8)
                .frame(maxWidth: fullWidth ? .infinity : nil)
                .background(Color.indigoAccent)
                .clipShape(Capsule())
        }
    }
}

struct AppleIntelligenceCard: View {
    @ObservedObject var downloadManager: ModelDownloadManager
    @EnvironmentObject var appleCoach: AppleIntelligenceCoach

    var body: some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 6) {
                            Image(systemName: "apple.intelligence")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundStyle(Color.indigoLight)
                            Text(verbatim: "Apple Intelligence")
                                .font(.system(size: 16, weight: .bold))
                                .foregroundStyle(Color.textPrimary)
                        }
                        Text("apple_intelligence_desc")
                            .font(AppTextStyle.bodyMedium)
                            .foregroundStyle(Color.textSecondary)
                    }
                    Spacer()

                    if appleCoach.availability == .available {
                        if downloadManager.usesAppleIntelligence {
                            Text("active_model")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(Color.indigoLight)
                        } else {
                            Button {
                                downloadManager.usesAppleIntelligence = true
                            } label: {
                                Text("Select")
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(Color.textPrimary)
                                    .padding(.horizontal, 16)
                                    .padding(.vertical, 8)
                                    .background(Color.indigoAccent)
                                    .clipShape(RoundedRectangle(cornerRadius: 12))
                            }
                        }
                    } else if appleCoach.availability == .modelNotReady {
                        ProgressView()
                            .tint(Color.indigoLight)
                    }
                }

                switch appleCoach.availability {
                case .available:
                    HStack(spacing: 6) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 14))
                            .foregroundStyle(Color.indigoLight)
                        Text("ready_to_use")
                            .font(AppTextStyle.labelSmall)
                            .foregroundStyle(Color.indigoLight)
                    }
                case .notEnabled:
                    Text("apple_intelligence_not_enabled")
                        .font(AppTextStyle.labelSmall)
                        .foregroundStyle(Color.textSecondary)
                case .modelNotReady:
                    Text("apple_intelligence_not_ready")
                        .font(AppTextStyle.labelSmall)
                        .foregroundStyle(Color.textSecondary)
                case .unsupported:
                    EmptyView()
                }
            }
        }
    }
}

/// LLM Hub the way the App Store lists an app. A tap anywhere on it opens its App Store page.
struct LlmHubCard: View {
    var body: some View {
        Button {
            AppStorePage.show(appID: LlmHubModels.appStoreID)
        } label: {
            GlassCard(padding: 14) {
                HStack(spacing: 14) {
                    let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
                    Image("LlmHubIcon")
                        .resizable()
                        .frame(width: 60, height: 60)
                        .clipShape(shape)
                        .overlay { shape.strokeBorder(Color.white.opacity(0.14), lineWidth: 0.5) }
                        .accessibilityHidden(true)

                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: "LLM Hub")
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(Color.textPrimary)
                        Text("llmhub_subtitle")
                            .font(.system(size: 13))
                            .foregroundStyle(Color.textSecondary)
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    Spacer(minLength: 0)

                    Text("llmhub_get")
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 7)
                        .background(Color.indigoAccent, in: Capsule())
                        .fixedSize()
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

struct ModelDownloadCard: View {
    let variant: ModelVariant
    /// The state of OpenSleep's own download.
    let ownState: DownloadState
    /// LLM Hub's download of the same file, which is used until OpenSleep has its own.
    let llmHubCopy: SharedModel?
    @ObservedObject var downloadManager: ModelDownloadManager
    @EnvironmentObject var storeKit: StoreKitManager
    var onRequirePremium: () -> Void = {}
    @State private var isExpanded = false

    private var fromLlmHub: Bool { llmHubCopy != nil && !ownState.hasFile }
    private var state: DownloadState { fromLlmHub ? .done : ownState }

    var body: some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(variant.displayName)
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(Color.textPrimary)
                        Text("Size: \(String(format: "%.1f", variant.sizeGB)) GB")
                            .font(AppTextStyle.bodyMedium)
                            .foregroundStyle(Color.textSecondary)
                    }
                    Spacer()

                    // Action buttons
                    switch state {
                    case .idle:
                        Button {
                            if storeKit.isPremium {
                                downloadManager.downloadModel(variant)
                            } else {
                                onRequirePremium()
                            }
                        } label: {
                            Text("download_model")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 16)
                                .padding(.vertical, 8)
                                .background(Color.indigoAccent)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                    case .downloading:
                        HStack(spacing: 12) {
                            Button {
                                downloadManager.pauseModelDownload(variant)
                            } label: {
                                Image(systemName: "pause.fill")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(Color.indigoLight)
                            }
                            Button {
                                downloadManager.cancelModelDownload(variant)
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(.red)
                            }
                        }
                    case .paused:
                        HStack(spacing: 12) {
                            Button {
                                downloadManager.downloadModel(variant)
                            } label: {
                                Image(systemName: "play.fill")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(Color.indigoLight)
                            }
                            Button {
                                downloadManager.cancelModelDownload(variant)
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(.red)
                            }
                        }
                    case .done:
                        HStack(spacing: 12) {
                            if downloadManager.activeVariant == variant {
                                Text("active_model")
                                    .font(.system(size: 14, weight: .bold))
                                    .foregroundStyle(Color.indigoLight)
                            } else {
                                Button {
                                    downloadManager.activeVariant = variant
                                } label: {
                                    Text("Select")
                                        .font(.system(size: 14, weight: .semibold))
                                        .foregroundStyle(Color.textPrimary)
                                        .padding(.horizontal, 16)
                                        .padding(.vertical, 8)
                                        .background(Color.indigoAccent)
                                        .clipShape(RoundedRectangle(cornerRadius: 12))
                                }
                            }
                            // Only LLM Hub deletes its models.
                            if !fromLlmHub {
                                Button {
                                    downloadManager.deleteModel(variant, keepActive: llmHubCopy != nil)
                                } label: {
                                    Image(systemName: "trash.fill")
                                        .font(.system(size: 16))
                                        .foregroundStyle(.red)
                                }
                            }
                            Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(Color.indigoLight)
                        }
                    case .failed(_):
                        HStack(spacing: 8) {
                            Text("Retry")
                                .font(.system(size: 12, weight: .bold))
                                .foregroundStyle(.red)
                            Button {
                                if storeKit.isPremium {
                                    downloadManager.downloadModel(variant)
                                } else {
                                    onRequirePremium()
                                }
                            } label: {
                                Image(systemName: "arrow.clockwise")
                                    .font(.system(size: 16))
                                    .foregroundStyle(.red)
                            }
                        }
                    }
                }

                // Progress panel
                if case .downloading(let progress, let speed, let downloaded, let total) = state {
                    VStack(alignment: .leading, spacing: 8) {
                        ProgressView(value: progress)
                            .tint(Color.indigoLight)
                            .background(Color.glassWhite)
                        HStack {
                            Text("\(formatSize(downloaded)) / \(formatSize(total))")
                                .font(AppTextStyle.labelSmall)
                                .foregroundStyle(Color.textSecondary)
                            Spacer()
                            Text(formatSpeed(speed))
                                .font(AppTextStyle.labelSmall.weight(.bold))
                                .foregroundStyle(Color.indigoLight)
                        }
                    }
                } else if case .paused(let progress, let downloaded, let total) = state {
                    VStack(alignment: .leading, spacing: 8) {
                        ProgressView(value: progress)
                            .tint(Color.textSecondary)
                            .background(Color.glassWhite)
                        HStack {
                            Text("\(formatSize(downloaded)) / \(formatSize(total))")
                                .font(AppTextStyle.labelSmall)
                                .foregroundStyle(Color.textSecondary)
                            Spacer()
                            Text("Paused")
                                .font(AppTextStyle.labelSmall.weight(.bold))
                                .foregroundStyle(Color.textSecondary)
                        }
                    }
                } else if state == .done {
                    HStack(spacing: 6) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 14))
                            .foregroundStyle(Color.indigoLight)
                        Text(fromLlmHub ? "llmhub_ready" : "ready_to_use")
                            .font(AppTextStyle.labelSmall)
                            .foregroundStyle(Color.indigoLight)
                    }
                    
                    if isExpanded {
                        Divider()
                            .background(Color.indigoLight.opacity(0.3))
                            .padding(.vertical, 8)
                            
                        ContextSizeSetting(modelId: variant.rawValue, downloadManager: downloadManager)
                        if variant.isGguf {
                            GgufSettings(
                                modelId: variant.rawValue,
                                file: fromLlmHub ? llmHubCopy?.url : URL(fileURLWithPath: downloadManager.modelPath(variant)),
                                downloadManager: downloadManager
                            )
                        }
                    }
                }
            }
        }
        .onTapGesture {
            if state == .done {
                withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                    isExpanded.toggle()
                }
            }
        }
    }

    private func formatSpeed(_ bytesPerSec: Double) -> String {
        if bytesPerSec >= 1024 * 1024 {
            return String(format: "%.1f MB/s", bytesPerSec / (1024 * 1024))
        } else if bytesPerSec >= 1024 {
            return String(format: "%.1f KB/s", bytesPerSec / 1024)
        } else {
            return String(format: "%.0f B/s", bytesPerSec)
        }
    }

    private func formatSize(_ bytes: Int64) -> String {
        let kb = Double(bytes) / 1024.0
        let mb = kb / 1024.0
        let gb = mb / 1024.0
        if gb >= 0.1 {
            return String(format: "%.2f GB", gb)
        } else if mb >= 0.1 {
            return String(format: "%.1f MB", mb)
        } else {
            return String(format: "%.1f KB", kb)
        }
    }
}

/// One of LLM Hub's models: it can be chosen and set up here, but only LLM Hub downloads or deletes it.
struct SharedModelCard: View {
    let model: SharedModel
    @ObservedObject var downloadManager: ModelDownloadManager
    @State private var isExpanded = false

    var body: some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(model.name)
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(Color.textPrimary)
                        Text("Size: \(String(format: "%.1f", Double(model.sizeBytes) / 1_073_741_824)) GB")
                            .font(AppTextStyle.bodyMedium)
                            .foregroundStyle(Color.textSecondary)
                    }
                    Spacer()

                    HStack(spacing: 12) {
                        if downloadManager.activeSharedModelId == model.id {
                            Text("active_model")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(Color.indigoLight)
                        } else {
                            Button {
                                downloadManager.activeSharedModelId = model.id
                            } label: {
                                Text("Select")
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(Color.textPrimary)
                                    .padding(.horizontal, 16)
                                    .padding(.vertical, 8)
                                    .background(Color.indigoAccent)
                                    .clipShape(RoundedRectangle(cornerRadius: 12))
                            }
                        }
                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(Color.indigoLight)
                    }
                }

                if isExpanded {
                    Divider()
                        .background(Color.indigoLight.opacity(0.3))
                        .padding(.vertical, 8)

                    ContextSizeSetting(modelId: model.id, downloadManager: downloadManager)
                    if model.isGguf {
                        GgufSettings(modelId: model.id, file: model.url, downloadManager: downloadManager)
                    }
                }
            }
        }
        .onTapGesture {
            withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                isExpanded.toggle()
            }
        }
    }
}

/// LLM Hub's "GPU layers" and "Flash streaming" for a GGUF model. A flash-streamed model has no layers on the GPU to set.
struct GgufSettings: View {
    let modelId: String
    let file: URL?
    @ObservedObject var downloadManager: ModelDownloadManager

    private struct Header {
        let layers: Int?
        let isMoe: Bool
    }

    /// By path, so a card that is opened again has its settings at once.
    private static var headers: [String: Header] = [:]
    @State private var header: Header?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let header = header ?? file.flatMap({ Self.headers[$0.path] }) {
                settings(header)
            }
        }
        .task(id: file) {
            guard let file, Self.headers[file.path] == nil else { return }
            // Reading a header walks the whole vocabulary, so not on the main thread.
            let (layers, isMoe) = await Task.detached { (GGUFLayerLimits.read(from: file), GGUFLayerLimits.isMoe(file)) }.value
            header = Header(layers: layers, isMoe: isMoe)
            Self.headers[file.path] = header
        }
    }

    @ViewBuilder
    private func settings(_ header: Header) -> some View {
        let flashStreaming = downloadManager.flashStreaming(for: modelId)
        if let layers = header.layers, !(header.isMoe && flashStreaming) {
            let chosen = min(downloadManager.gpuLayers(for: modelId) ?? layers, layers)
            Text("gpu_layers_label \(chosen)")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(Color.indigoLight)
            Slider(
                value: Binding(
                    get: { Double(chosen) },
                    // The full position is saved as "all of them".
                    set: { downloadManager.setGpuLayers(Int($0) < layers ? Int($0) : nil, for: modelId) }
                ),
                in: 0...Double(layers),
                step: 1
            )
            .tint(Color.indigoLight)
        }
        if header.isMoe {
            Toggle(isOn: Binding(
                get: { flashStreaming },
                set: { downloadManager.setFlashStreaming($0, for: modelId) }
            )) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("flash_streaming_title")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.indigoLight)
                    Text("flash_streaming_hint")
                        .font(AppTextStyle.bodySmall)
                        .foregroundStyle(Color.textSecondary)
                }
            }
            .tint(Color.indigoAccent)
        }
    }
}

struct ContextSizeSetting: View {
    let modelId: String
    @ObservedObject var downloadManager: ModelDownloadManager

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("setting_context_size")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(Color.indigoLight)

            let contextSize = downloadManager.contextSize(for: modelId)
            Text("\(contextSize) tokens")
                .font(AppTextStyle.bodyMedium)
                .foregroundStyle(Color.textPrimary)

            Slider(
                value: Binding(
                    get: { Double(contextSize) },
                    set: { downloadManager.setContextSize(Int($0), for: modelId) }
                ),
                in: 2048...8192,
                step: 1024
            )
            .tint(Color.indigoLight)
        }
    }
}

struct PrivacySheetView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack {
            Color.navyDeep.ignoresSafeArea()
            
            VStack(spacing: 0) {
                // Handle bar
                Capsule()
                    .fill(Color.textTertiary.opacity(0.5))
                    .frame(width: 36, height: 5)
                    .padding(.top, 12)
                    .padding(.bottom, 20)
                
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        Text("privacy_title")
                            .font(.system(size: 28, weight: .bold))
                            .foregroundStyle(Color.indigoLight)
                        
                        Text("privacy_body")
                            .font(AppTextStyle.bodyMedium)
                            .foregroundStyle(Color.textPrimary)
                            .lineSpacing(6)
                        
                        Spacer(minLength: 24)
                        
                        Button {
                            dismiss()
                        } label: {
                            Text("cancel") // cancel is localized to "Cancelar"/"Done" which fits close button perfectly
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(.white)
                                .frame(maxWidth: .infinity)
                                .padding()
                                .background(Color.indigoAccent)
                                .clipShape(RoundedRectangle(cornerRadius: 16))
                        }
                    }
                    .padding(.horizontal, 24)
                    .padding(.bottom, 32)
                }
            }
        }
    }
}
