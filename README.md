# Kaiwa 会話 — speak-first Japanese conversation practice (Android / Pixel 8)

Two modes:
- **Free talk** – open conversation with an AI partner at your level.
- **Vocab practice** – paste vocab (+ grammar) from class; the tutor steers the conversation so *you* have to use it, and ticks off each word you produce.

Loop: tap mic → speak Japanese → your words appear in kanji / kana / romaji (with a "Better:" correction card when needed) → the tutor answers in kanji / kana / romaji (English on tap) and speaks it → mic re-opens automatically. Switch the mic to **English help** to ask "how do I say…?". Tap "Stuck? Show ideas" for two example answers.

## Setup on the phone
1. Copy `app/build/outputs/apk/release/app-release.apk` to the phone and open it (allow "install unknown apps" for your file manager / browser), or with USB debugging: `adb install -r app/build/outputs/apk/release/app-release.apk`.
2. Open Kaiwa → ⚙ Settings → paste a Claude API key (console.anthropic.com → API Keys). Pick your level.
3. Optional (faster, works offline): Settings → System → Languages → Speech → On-device recognition → add Japanese.

## Updating
Bump `versionCode` (and `versionName`) in `app/build.gradle.kts`, then:
```
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```
Updates install over the old version (keeping your vocab lists and settings) **only if signed with the same key**.

## Signing key — back it up
- Keystore: `~/.kaiwa-signing/kaiwa-release.jks`, passwords in `~/.kaiwa-signing/keystore.properties` (copied to `./keystore.properties`, git-ignored).
- If you lose it you can't update the installed app; you'd have to uninstall (losing local data) and reinstall. Keep a copy somewhere safe (password manager / encrypted drive).

## Development
- Tutor prompt + JSON schema: `app/src/main/java/app/kaiwa/ai/Tutor.kt`
- Speech (recognizer + TTS): `app/src/main/java/app/kaiwa/speech/Speech.kt`
- Conversation state machine: `app/src/main/java/app/kaiwa/ui/ChatViewModel.kt`
- Live prompt tests (real API, a few cents):
  `ANTHROPIC_API_KEY=sk-ant-... ./gradlew :app:testDebugUnitTest --tests '*TutorLiveTest*' -i`

Model: Claude Opus 5.5 at low effort by default (switchable to Sonnet 5.5 / Haiku 5.5 in Settings). Requests use the server-side refusal fallback (beta) on Opus/Sonnet.
