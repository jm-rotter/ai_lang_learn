# Kaiwa 会話 — speak-first Japanese conversation practice (Android / Pixel 8)

Fully on-device: no API key, no internet permission, nothing leaves the phone.

Two modes:
- **Free talk** – open-ended conversation with an AI partner at your level.
- **Vocab practice** – paste vocab (+ grammar) from class; the tutor steers the conversation so *you* have to use it, and ticks off each word you produce.

Loop: tap the mic once → speak Japanese → the tutor starts answering out loud while your words appear in kanji / kana / romaji, followed by a "More natural:" card with a one-line grammar note → the mic re-opens by itself, so the conversation just keeps going. Tap **Explain** under any tutor message for the meaning, key words and grammar in English, **Stuck? Ideas** for two example answers, or tap a bubble to reveal its English. Switch the mic to **English help** to ask "how do I say…?".

## Setup on the phone (on-device, no API key)
1. Install the APK: `adb install -r app/build/outputs/apk/release/app-release.apk` (or copy it over and open it).
2. **Speech-to-text (offline):** Settings → System → Languages → Speech → On-device recognition → download **Japanese** (and English for the "English help" mic). Without the pack the phone may use the network for recognition (still no API tokens).
3. **Text-to-speech (offline):** Settings → System → Languages → Text-to-speech output → Google engine ⚙ → Install voice data → **Japanese**.
4. **Tutor model:** download a LiteRT-LM `.litertlm` model onto the phone and pick it in Kaiwa → ⚙ Settings → *Choose model file*. It is copied into the app once (~3 GB, wait for the bar).
   - Recommended: **Gemma 3n E2B** `gemma-3n-E2B-it-int4.litertlm` from https://huggingface.co/google/gemma-3n-E2B-it-litert-lm (free, but you must log in and accept Google's Gemma license first).
   - No-login fallback: `Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm` from https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct (noticeably weaker Japanese).
   - Put the file on the phone with `adb push <file> /sdcard/Download/` or download it in the phone's browser.
5. Pick your level. Done: everything runs on the phone.

### How a turn works on-device
mic → Android's on-device recognizer → Japanese text → Gemma streams a Japanese reply first, then a correction + short English explanation + the reply's English translation (the reply is spoken as soon as it is complete) → the app derives kana/romaji offline (kuromoji) → Android TTS speaks the reply → mic re-opens.
Expect roughly 5–15 s per reply on a Pixel 8 (CPU; the first reply also loads the model).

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
- On-device tutor (LiteRT-LM engine, small-model prompt, reply parser): `ai/LocalTutor.kt`; kana/romaji: `ai/Reading.kt` (tests in `LocalTutorTest`)
- Speech (recognizer + TTS): `app/src/main/java/app/kaiwa/speech/Speech.kt`
- Conversation state machine: `app/src/main/java/app/kaiwa/ui/ChatViewModel.kt`
- Unit tests (parsing, kana/romaji): `./gradlew :app:testDebugUnitTest`
