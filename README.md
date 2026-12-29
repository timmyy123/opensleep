# OpenSleep

OpenSleep tracks your sleep stages with just your phone, no watch or ring, and has an AI sleep coach that runs on the device. It's a native app for iPhone, iPad and Android.

<p>
  <a href="https://apps.apple.com/us/app/open-sleep/id6775201826"><img src="https://upload.wikimedia.org/wikipedia/commons/3/3c/Download_on_the_App_Store_Badge.svg" alt="Download on the App Store" height="40" /></a>
  &nbsp;&nbsp;
  <a href="https://play.google.com/store/apps/details?id=tech.opensleep"><img src="./google-play-badge.svg" alt="Get it on Google Play" height="40" /></a>
</p>

Sleep tracking is free. The AI sleep coach is a one-time purchase with no subscription.

## Sleep tracking

Pick one of two ways to track:

- **Sonar:** leave the phone on the nightstand. It plays a quiet 18 to 22 kHz sweep, above what most adults can hear, and picks up your movement from the echo. The sound is analyzed as it comes in and never saved.
- **Mattress:** put the phone on the mattress next to you, and the motion sensor follows your movement.

In the morning you get your night as awake, REM, light and deep sleep, plus a history by day, week, month and year. Nights can be saved to Apple Health or Health Connect, and OpenSleep can show sleep already recorded there.

## AI sleep coach

Ask about your night, your routine or why you wake up tired. The coach sees your sleep data and answers on the device. You choose the model:

| Model | iPhone and iPad | Android |
| :--- | :--- | :--- |
| Gemma 4 E2B and E4B | Yes | Yes |
| LFM3 1.7B | Yes | Yes |
| Built into the system | Apple Intelligence | Gemini Nano, on supported phones |
| Your models from LLM Hub | Yes | Coming soon |

## Works with LLM Hub

[LLM Hub](https://github.com/timmyy123/LLM-Hub) is our other open-source app, for chat, image, video and music generation on your own device. If you have both, OpenSleep's coach can use the language models you already downloaded in LLM Hub, so you don't download or store them twice.

- **No setup:** the models show up in OpenSleep's settings by themselves.
- **Read only:** OpenSleep only reads the models. You download and delete them in LLM Hub.
- **Separate data:** your sleep records and chats stay in OpenSleep's own storage.

On iPhone and iPad this needs OpenSleep 1.0.8 and LLM Hub 1.7.0, or later. On Android it's coming in an update to both apps.

[Get LLM Hub on the App Store](https://apps.apple.com/app/id6762511820), or see its [GitHub page](https://github.com/timmyy123/LLM-Hub) for Android and desktop.

## Privacy

There's no account and no OpenSleep server. Sleep analysis and AI chats run on your device, and your nights and chats are stored there. The app goes online to download AI models and to handle the Premium purchase. Once a model is downloaded, tracking and the coach work offline.

## Built with

| | iPhone and iPad | Android |
| :--- | :--- | :--- |
| Language and UI | Swift, SwiftUI | Kotlin, Jetpack Compose |
| Storage | SwiftData | Room |
| Health data | Apple Health | Health Connect |
| AI engines | LiteRT-LM, llama.cpp, Apple Foundation Models | LiteRT-LM, llama.cpp, ML Kit GenAI |
| Minimum version | iOS 26 | Android 9 |

## Build it yourself

**iPhone and iPad:** open `ios/opensleep/opensleep.xcodeproj` in Xcode, choose your own signing team and run it on a device.

**Android:** open the `android` folder in Android Studio, or run:

```bash
cd android && ./gradlew assembleDebug
```

| Folder | What's in it |
| :--- | :--- |
| `ios/` | The iPhone and iPad app |
| `ios/opensleep/LocalPackages/` | Google's Swift code for LiteRT-LM, and the llama.cpp build from LLM Hub |
| `android/` | The Android app |
| `store/` | Store texts, screenshots and the web tool that makes them. Not part of the app. |

## Contact

Found a bug or have an idea? [Open an issue](https://github.com/timmyy123/opensleep/issues) or email [timmy@opensleep.tech](mailto:timmy@opensleep.tech).

OpenSleep is a wellness tool, not a medical device.
