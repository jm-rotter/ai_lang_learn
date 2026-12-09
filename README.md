# Kaiwa 会話 — offline Japanese speaking practice (Android / Pixel 8)

Talk to a Japanese conversation partner that runs **entirely on your phone**: no cloud API, no account, and the app has no INTERNET permission.

Tap the mic, speak Japanese, and the tutor answers out loud in 1–2 short sentences with a follow-up question, so the conversation keeps going. If your Japanese had a mistake, a short **(tip)** with the more natural phrasing appears under the reply (it is shown, never spoken). **Explain** under any tutor message gives the English translation, key words and grammar; **Stuck? Ideas** suggests two answers. Romaji / kana can be toggled in Settings. The status bar at the top shows live **ASR time, time-to-first-token, tokens/sec and RAM**.

Modes: **Free talk**, and **Vocab practice** (paste your class vocab/grammar; the tutor steers the talk so you must use the words, and ticks off the ones you say).

## How a turn works
1. **Speech-to-text:** Android's `SpeechRecognizer` (`ja-JP`, `EXTRA_PREFER_OFFLINE`; the fully on-device recognizer on Android 13+). Partial transcripts show live.
2. **LLM:** a small quantized model through Google's LiteRT-LM, **streamed** token by token into the chat bubble. Replies are capped at 120 tokens, the context is a rolling window of the last 4 exchanges, and the conversation budget is 2048 tokens (small KV cache).
3. **Sentence-by-sentence TTS:** as soon as a sentence ends (`。！？` or a newline) it is queued into Android `TextToSpeech` (`Locale.JAPAN`, `QUEUE_ADD`), so you hear the start of the answer while the rest is still being generated. Markdown, furigana brackets, English notes and the `(tip)` are stripped before speaking.
4. Kana and romaji come from an offline dictionary tokenizer (kuromoji), not from the model.

## Setup
1. **Install the APK** (from the GitHub release, or `./gradlew assembleRelease`): `adb install -r app-release.apk`. Open Kaiwa once so Android creates its data folder.
2. **Offline speech packs** (Settings → System → Languages): *Speech → On-device recognition → Japanese* (and English for the "English help" mic), and *Text-to-speech output → Google ⚙ → Install voice data → Japanese*.
3. **Model** — on your computer, with the phone connected over USB debugging:
   ```
   ./setup_model.sh
   ```
   This downloads **Qwen2.5-1.5B-Instruct** (`.litertlm`, ~1.6 GB, no login), pushes it to `/sdcard/Android/data/app.kaiwa/files/`, and checks `./gradlew assembleDebug` builds. Options:
   | `MODEL=` | file | size | notes |
   |---|---|---|---|
   | `qwen2.5-1.5b` (default) | `Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm` | 1.6 GB | best Japanese of the small options, no login |
   | `gemma3-1b` | `gemma3-1b-it-int4.litertlm` | 0.6 GB | smallest/fastest; gated: accept the license at huggingface.co/litert-community/Gemma3-1B-IT and pass `HF_TOKEN=hf_…` |
   | `qwen3.5-0.8b` | `Qwen3.5-0.8B_int8.litertlm` | 1.0 GB | no login |

   Manual: `adb push <file>.litertlm /sdcard/Android/data/app.kaiwa/files/`, or download it on the phone and use Settings → *Choose model file* (copies it into the same folder). Settings shows the model the app found there.

**Why not `/sdcard/Download/`?** Since Android 11, apps can't read arbitrary files from Download without all-files access, so the app reads from its own external folder (which `adb push` can write to) or imports through the file picker.

**Format:** the app uses LiteRT-LM, so models must be `.litertlm`. llama.cpp `.gguf` and MediaPipe `.task` files won't load. Qwen3.5-2B exists as `.litertlm` but is int8 (2.1 GB), over a ~2.2 GB total-memory budget; it is also affected by an upstream LiteRT-LM bug when conversations are recreated on one engine (fixed in runtime 0.20, which this build can't use yet, see below).

## Memory and speed
With Qwen2.5-1.5B q8 expect roughly 1.7–2.1 GB process RAM (the status bar shows it live) and a few seconds to the first spoken sentence on the CPU. Settings → *Use GPU* is experimental; it falls back to CPU on failure. If it's slow or RAM is tight, switch to `gemma3-1b`.

## Updating / signing
Bump `versionCode`/`versionName` in `app/build.gradle.kts`, then `./gradlew :app:assembleRelease` and `adb install -r app/build/outputs/apk/release/app-release.apk`. Updates only install over the old app if signed with the same key.
- Keystore: `~/.kaiwa-signing/kaiwa-release.jks`, passwords in `~/.kaiwa-signing/keystore.properties` (copied to `./keystore.properties`, git-ignored). Back it up; losing it means uninstalling (and losing local vocab lists) to update.

## Development
- Model loading, streaming, rolling context, reply parsing and the system prompt: `app/src/main/java/app/kaiwa/ai/LocalTutor.kt`
- Kana / romaji (kuromoji): `ai/Reading.kt`
- Speech (recognizer + sentence-queued TTS): `speech/Speech.kt`
- Conversation state machine and metrics: `ui/ChatViewModel.kt`
- Tests: `./gradlew :app:testDebugUnitTest`
- Build notes: Kotlin 2.4 (required by LiteRT-LM's metadata) and LiteRT-LM pinned to 0.19.1, since 0.20+ ships Java 25 bytecode that AGP 8.7's R8 rejects; release lint is off because AGP 8.7's lint can't read Kotlin 2.4.
