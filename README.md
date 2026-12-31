# Pocket TTS for Android

An unofficial, fully on-device Android port of [Kyutai's Pocket TTS](https://github.com/kyutai-labs/pocket-tts):

* **A system text-to-speech engine**: pick it in *Settings → Accessibility → Text-to-speech output* and
  TalkBack, other screen readers, e-book readers and any app using `TextToSpeech` speak with it.
  It streams audio, so speech starts after a couple of 80 ms frames. It honours the speech rate and
  pitch that TalkBack sends, using a pitch-preserving time stretch, and it exposes every voice as an
  Android `Voice` under its own name, such as "Alba, English".
  It also speaks on the lock screen after a reboot, before the first unlock (see below).
* **A companion app** for playing with the model:
  * **Speak**: a playground. Pick a voice, write or paste a text (or take an example in the voice's
    language) and press Speak. Play the result again, save it or share it as a WAV. Speed and pitch
    are on the screen; "More settings" has every generation knob (temperature, LSD steps, EOS
    padding, seed, first-packet size) and the latency of the last run.
  * **Voices**: the 27 Kyutai voices (downloaded on demand) plus your own voices:
    * **Record**: clone from 5 to 15 s of microphone audio. Consent is required.
    * **Import**: clone from any audio file Android can decode.
    * **Kyutai library**: clone the public source clip of a built-in voice, which gives you an
      editable copy.
    * **Remix**: a voice reads a reference text with extra sampling variation. The result is
      tape-shifted in pitch and formants, then re-cloned. This makes a new, different speaker.
    * **Blend** (experimental): two voices read the same text, and their speaker embeddings are
      aligned and interpolated.
    * **One list**: filter by recommended, downloaded or your own voices, narrow it to a language,
      sort by recommendation, name, language or date, or search by name, language or gender.
      Recommended means the default voice, native speakers of the language, and for English the
      audiobook readers.
    * Open a voice and choose "Use for English" (or another language) to make it the system default.
    * **Export and import**: save one voice or all of them as a `.pocketvoice` file, or share a
      voice. Opening or sharing such a file to Pocket TTS on any phone imports the voices in it.
  * **Models**: download or delete language models. See the table below.
  * **Settings**: extra speed for screen readers, temperature, consistent delivery (seeded by the
    text), threads, decoder precision, and a link to the system TTS settings.
  * **Updates**: when the app opens, or when you press "Check for updates" in Settings, it looks for a
    newer release on GitHub. The update screen shows the release notes of every version you missed
    before anything is downloaded. The APK is checked against GitHub's checksum, and Android asks before
    installing it. You can skip a version, or turn off the check when the app opens.

Nothing you type, record or generate leaves the phone. The network is used only to download models and
built-in voices, and to look for and download updates of the app. The speech service itself never looks
for updates.

## Languages

| Language | Model | Voices | Cloning |
|---|---|---|---|
| English, December 2026 (default) | Kyutai `english_2026-10_wer_rl` (ONNX by [stephvax](https://huggingface.co/stephvax/pocket-tts-onnx)) | 27 Kyutai voices | yes |
| English, small (56 MB) | Kyutai `english_18m_refl_2026-10` (ONNX by [btxev3](https://huggingface.co/btxev3/pocket-tts-onnx)) | 27 Kyutai voices | yes |
| English, April 2026 | Kyutai `english_2026-04` (ONNX by KevinAHM) | 27 Kyutai voices | yes |
| German, French, Spanish, Italian, Portuguese | Kyutai, 6-layer (ONNX by btxev3) and 24-layer (ONNX by stephvax) | 27 Kyutai voices | yes |
| Dutch | Kyutai (ONNX by lineofflight) | 27 Kyutai voices | no (no encoder in the export) |
| Polish | [shefowl](https://huggingface.co/shefowl/pocket-tts-polish-6l), CC BY 4.0 (ONNX by btxev3) | Lektorka, Kyutai clips | yes |
| Hindi | [Saryps Labs](https://huggingface.co/saryps-labs/pocket-tts-hindi), CC BY 4.0 | Kyutai clips, cloned on the phone | yes |
| Tamil | [Prasad Vittaldev](https://huggingface.co/prasadvittaldev/pocket-tts-tamil-onnx-int4), CC BY 4.0, int4 | Geetha | yes |
| Telugu | [Prasad Vittaldev](https://huggingface.co/prasadvittaldev/pocket-tts-telugu-female-syspin), MIT, int4 | Syspin (one fixed voice) | no effect |
| Hindi, Marathi, Tamil, Telugu, Kannada, Malayalam in one model, also mixed with English | [Thanushttk](https://huggingface.co/Thanushttk/pocket-tts-multilingual), CC BY 4.0 (ONNX by btxev3) | Geetha, Syspin, Kyutai clips | yes |
| Basque | [itzune](https://huggingface.co/itzune/pocket-tts-basque-onnx), CC BY 4.0 | Maider, Antton, Nahia, Ane, Aitor | yes |
| Indonesian | [anak10thn](https://huggingface.co/anak10thn/pocket-tts-indonesian), CC BY 4.0 | 4 Common Voice speakers (CC0) | yes |

The community models come from three different exporters. The engine handles all of them:

* **State manifests:** read from `bundle.json` when it has one, otherwise inferred from the graph
  inputs (zero-filled, as PocketTTS.cpp does).
* **Graph formats:** float16 KV caches, int4 (`MatMulNBits`) transformers, and external
  `.onnx.data` weights.
* **Numbers:** most models apart from the English and Indian multilingual ones were trained on
  spelled-out text and cannot read digits. For those, numbers, times, `%` and currency signs are
  written as words first, using Android's own number spelling (`NumberText`). Telugu and Basque,
  which Android has no number words for, are read digit by digit.
* **Tokenizers:** SentencePiece unigram, and also BPE with the `nmt_nfkc` normalizer. The
  normalizer is implemented with its precompiled double-array char map, so token ids match
  `sentencepiece` exactly.
* **Per-model tuning:** end-of-speech thresholds of −1 for Hindi and −6 for Indonesian, and no
  added final period where the model wasn't trained with one.

Not included:

* [Pravega](https://huggingface.co/dheeyantra/pravega-pocket-tts) covers 20 languages,
  including Bengali, Marathi and Gujarati, but its licence is research-only.
* Greek and some other exports ship without a voice encoder or voices.

You can import other converted models yourself, see below.

## Importing a model

**Models → Import a model from a file** adds a model the app does not list. The file is a zip of one
ONNX export of a Pocket TTS checkpoint, at the top of the zip or in a folder:

* `bundle.json`, and the tokenizer and `bos_before_voice.npy` it names
* `text_conditioner`, `flow_lm_main`, `flow_lm_flow` and `mimi_decoder`, each as `.onnx`,
  `_int8.onnx` or `_int4.onnx`
* `mimi_encoder` (optional), needed for cloning and for your own voices
* `voices/` (optional): recordings, Kyutai `.safetensors` states, or the `.bin` embeddings of
  btxev3's exports. Without it the model starts with clips from Kyutai's library.
* `pocketmodel.json` (optional) fills in the import form:
  `{"name": "My Czech", "languages": ["cs"], "credit": "...", "sampleText": "..."}`

For example, zip one of the folders of
[btxev3/pocket-tts-onnx](https://huggingface.co/btxev3/pocket-tts-onnx). PyTorch checkpoints
(`model.safetensors`) have to be converted first.

The app takes only the files it knows, checks that they are complete, and lets the model speak
silently before adding it. An imported model becomes the one Android uses for its language only if
no other installed model speaks it. You can change that in the Models tab.

## How it works

```
text ─► SentencePiece (Kotlin port) ─► text_conditioner.onnx ─┐
voice: Kyutai state .safetensors │ mimi_encoder.onnx(clip) ───┤
                                                              ▼
            flow_lm_main.onnx (6-layer transformer, KV cache) ── per 80 ms frame ──►
            flow_lm_flow.onnx (LSD/flow sampler head) ─► 32-d latent ─► mimi_decoder.onnx ─► 24 kHz PCM
```

* `core/` is a pure Kotlin/JVM library with no Android dependency. It contains the tokenizer,
  the text chunking (a port of `text_chunking.py`), the safetensors and npy readers, the ONNX
  Runtime pipeline, the resampler, and a Sonic-style speed and pitch processor. Because it does
  not depend on Android, it is tested on the desktop.
* `app/` is the Android app. It holds the `TextToSpeechService`, the model and voice stores, and
  the Compose UI.
* The ONNX graphs come from
  [KevinAHM/pocket-tts-onnx](https://huggingface.co/KevinAHM/pocket-tts-onnx). Downloads are
  pinned to a commit, and the app uses the int8 transformer and the fp32 Mimi decoder. The int8
  decoder quantises activations on every call, so its output depends on how frames are batched.
  The fp32 decoder streams bit-exactly.
* The transformer runs on a background thread while the caller's thread decodes and plays. Frames
  are decoded as soon as they exist, in batches of 2 → 3 → 5 → 8 → 12 frames, and every call can
  be cancelled between frames. TalkBack interrupts speech constantly, so cancellation matters.

## Speaking before the first unlock

After a reboot, Android keeps an app's normal storage encrypted until the phone is unlocked once. A
screen reader needs its voice before that, so the TTS service is `directBootAware`, and `AppStorage`
splits the app's files:

* **Boot storage** (device-protected, readable as soon as Android starts): models, built-in voices
  and settings. It also holds the voice print and name of each model's starred custom voice, so that
  voice speaks on the first lock screen too.
* **Private storage** (readable after the first unlock): the recordings and notes of custom voices,
  and the names and voice prints of the ones that are not starred.

A custom voice that is not starred becomes available at the first unlock. Until then the engine
answers with the starred voice. Installs from 0.1 are moved over the first time the app or the TTS
service runs after the update, which has to happen once while the phone is unlocked.

## Voice files

A `.pocketvoice` file is a zip with `voices.json` (names and origins) and one `<id>/reference.wav` per
voice: the clip a voice is cloned from, which every model turns into its own voice print. A blended
voice also carries `<id>/emb_<model>.safetensors`, because its voice print is mixed from two voices and
cannot be computed from a recording. Voices you already have are skipped on import, and a name that is
taken gets a number.

## Performance

These numbers are from a Snapdragon 7s Gen 3 phone (motorola edge 70 fusion), English model,
reading a 15 s paragraph. Each figure is the median of runs interleaved across
configurations, so thermal throttling affects all of them equally.

| | Before tuning | Now |
|---|---|---|
| Generation speed | 1.17× real time | 1.64× real time |
| Time to first audio | 487 ms | 242 ms |
| Silent gaps at 1× rate | 1.07 s | none |
| Silent gaps at 2× rate | 5.0 s | 2.85 s |

What changed:

* **Smaller KV cache.** The transformer's cache is re-declared with 512 positions instead of
  1000. `OnnxShapePatcher` does this once, in place, and the output stays bit-identical. Every
  frame was copying the whole cache through `ScatterND`.
* **No spin-waiting.** ONNX Runtime's thread pools no longer busy-wait between ops. The
  transformer and the decoder run concurrently, so spinning pools were stealing cores from
  each other.
* **XNNPACK decoder.** The Mimi decoder runs on the XNNPACK execution provider.
* **Adaptive decoder batches.** Every decoder call has a large fixed cost. The batch size now
  depends on how much audio is buffered ahead of playback: small when playback is about to run
  dry, up to 16 frames when it is comfortably ahead.

The rest of each step is mostly per-op overhead, from about 1,500 small, dynamically shaped
ops. Newer exports have less of it. On the same phone, the three English models compare like this:

| | Time to first audio | Generation speed |
|---|---|---|
| April 2026 (the one measured above) | 211 to 247 ms | about 1.8× real time |
| December 2026 (default) | 147 to 191 ms | about 2.5× real time |
| Small | 63 to 78 ms | over 5× real time |

## Verification

`./gradlew :core:test` checks the Kotlin pipeline against an independent Python / onnxruntime
reference, given `POCKET_TTS_BUNDLE` (a bundle directory that also holds `alba.safetensors`) and
`POCKET_TTS_GOLDEN`:

* Token IDs match `sentencepiece` exactly, including byte fallback, emoji, and leading spaces.
* The voice encoder matches within 2e-7.
* The latents and audio are bit-identical when the reference uses the same onnxruntime version
  as the app (`onnxruntime` in `gradle/libs.versions.toml`).
* The time stretcher keeps pitch at 0.6× to 3.5× speed, and the pitch shift keeps duration.

Whisper transcribes the generated speech correctly, including at 2× speed.

`./gradlew :app:connectedDebugAndroidTest` runs on a phone. It downloads the English model,
measures latency and speed, clones a voice, and drives the real system `TextToSpeech` service.

## Install

Download `pocket-tts-android-<version>.apk` from the
[latest release](https://github.com/Glowing-Radiant/pocket-tts-android/releases/latest) and install
it (`adb install -r <file>`, or open the APK on the phone and allow installing from this source).
Releases are built and signed by GitHub Actions from the tagged source.

Then enable it in *Settings → Accessibility → Text-to-speech output*, and download a language model
from the app's **Models** tab before the first use. arm64-v8a and x86_64 are included; the APK is
about 83 MB and models are downloaded on demand.

## Build

JDK 17+ and the Android SDK (API 36) are needed:

```
./gradlew :app:assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

That falls back to the debug signing key, which is enough to install and test. To sign with a real
key, copy `keystore.properties.example` to `keystore.properties` (git-ignored) and fill it in, or
set `POCKET_TTS_KEYSTORE`, `POCKET_TTS_KEYSTORE_PASSWORD`, `POCKET_TTS_KEY_ALIAS` and
`POCKET_TTS_KEY_PASSWORD` in the environment.

## Licences and use

Pocket TTS code is MIT and its weights are CC BY 4.0 (Kyutai). The ONNX export is by KevinAHM.
The built-in voices come from `kyutai/tts-voices`; see that repository for their licences.

Kyutai's terms prohibit two kinds of use:

* Cloning a voice without the speaker's explicit consent.
* Presenting generated audio as a real recording, or any other deceptive use.
