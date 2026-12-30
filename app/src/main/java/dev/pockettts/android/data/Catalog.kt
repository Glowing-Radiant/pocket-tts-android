package dev.pockettts.android.data

import java.util.Locale

/** Where a model's files live on Hugging Face, pinned to a commit. */
data class HfSource(val repo: String, val rev: String, val dir: String = "") {
    fun url(file: String) = "https://huggingface.co/$repo/resolve/$rev/$dir$file"
    fun treeUrl() = "https://huggingface.co/api/models/$repo/tree/$rev/${dir.trimEnd('/')}"
    val pageUrl: String get() = "https://huggingface.co/$repo"
}

/** A voice that ships with a model. */
data class BuiltinVoice(
    val key: String,
    val label: String,
    val gender: String,
    /** Public source clip in kyutai/tts-voices (Kyutai voices only), for "clone from library". */
    val origin: String? = null,
    val kind: Kind = Kind.KYUTAI_STATE,
    /** For [Kind.REPO_STATE] / [Kind.CLIP]: absolute URL of the file. */
    val url: String? = null,
    /** The speaker's own language (ISO 639-1); null means the language of the model it ships with. */
    val native: String? = null,
) {
    enum class Kind {
        /** Precomputed transformer state from kyutai/pocket-tts-without-voice-cloning (per model). */
        KYUTAI_STATE,
        /** Precomputed transformer state shipped in the model's own repository. */
        REPO_STATE,
        /** An audio prompt, cloned on the phone with the model's voice encoder. */
        CLIP,
    }
}

/** A downloadable language model (an ONNX export of one Pocket TTS checkpoint). */
data class BundleSpec(
    val id: String,
    val title: String,
    val locale: Locale,
    val layers: Int,
    val approxMb: Int,
    val note: String,
    val source: HfSource,
    /** Files to download; the transformer may be int8 or int4, the encoder is optional. */
    val files: List<String>,
    /** Licence and attribution shown in the app. */
    val credit: String,
    val voices: List<BuiltinVoice>,
    val defaultVoice: String,
    /** Model-specific tuning written next to bundle.json (see BundleConfig.OVERRIDES_FILE). */
    val overrides: String? = null,
    /** Language folder in kyutai/pocket-tts-without-voice-cloning for [BuiltinVoice.Kind.KYUTAI_STATE] voices. */
    val kyutaiVoices: String? = null,
    /** Revision of that repository which has the voices for this model. */
    val kyutaiVoicesRev: String = Catalog.VOICES_REV,
    /** Tells this model apart from others of its language in voice names, e.g. "December" or "small". */
    val edition: String = "",
    /** Raised when [source] changes. Installs of a lower version keep working and are offered an update. */
    val version: Int = 1,
    /** Further languages of a model that speaks several. */
    val alsoSpeaks: List<Locale> = emptyList(),
    /** Added by the user from a file (see [ModelImporter]); there is nothing to download. */
    val imported: Boolean = false,
    /** A sentence to try the model with, for languages the app has none for. */
    val sampleText: String? = null,
) {
    val languageTag: String get() = locale.toLanguageTag()
    val locales: List<Locale> get() = listOf(locale) + alsoSpeaks
    /** The locale this model has for an ISO 639-1 [language]. */
    fun localeFor(language: String): Locale? = locales.firstOrNull { it.language == language }
    /** Custom (cloned) voices need the model's own voice encoder. */
    val canClone: Boolean get() = files.any { it.startsWith("mimi_encoder") }
    fun voice(key: String) = voices.firstOrNull { it.key == key }
}

object Catalog {
    // Pinned revisions so a model update upstream cannot silently change installed behaviour.
    private val KEVIN = HfSource("KevinAHM/pocket-tts-onnx", "58a6d00cf13d239b6748cb0769f35c580a8f606c")
    private val STEPHVAX = HfSource("stephvax/pocket-tts-onnx", "2e4b52667ad0a0f45de61b0bf5065d320c0bdb28", "onnx/english_2026-10_wer_rl/")
    private val BTXEV3 = HfSource("btxev3/pocket-tts-onnx", "042402264d4543bf193bf3f1c6320679fc354674", "english_18m_refl_2026-10/")
    private val INT8_FILES = listOf(
        "bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow_int8.onnx",
        "mimi_decoder_int8.onnx", "text_conditioner_int8.onnx", "mimi_encoder_int8.onnx",
    )
    const val VOICES_REPO = "kyutai/pocket-tts-without-voice-cloning"
    const val VOICES_REV = "a7056f505a4a8ca72d8b5fb1440071d6f1a35739"
    const val CLIPS_REPO = "kyutai/tts-voices"
    const val CLIPS_REV = "323332d33f997de8394f24a193e1a76df720e01a"

    private const val KYUTAI_CREDIT = "Kyutai Pocket TTS (weights CC BY 4.0); ONNX export by KevinAHM."
    private val KEVIN_FILES = listOf(
        "bundle.json", "tokenizer.model", "bos_before_voice.npy",
        "flow_lm_main_int8.onnx", "flow_lm_flow_int8.onnx", "mimi_decoder.onnx",
        "text_conditioner.onnx", "mimi_encoder.onnx",
    )

    fun clipUrl(path: String) = "https://huggingface.co/$CLIPS_REPO/resolve/$CLIPS_REV/$path"

    /** Kyutai's predefined voices and the public recordings they were made from (pocket_tts/utils/utils.py). */
    val kyutaiVoices = listOf(
        BuiltinVoice("alba", "Alba", "female", "alba-mackenna/casual.wav"),
        BuiltinVoice("marius", "Marius", "male", "voice-donations/Selfie.wav"),
        BuiltinVoice("javert", "Javert", "male", "voice-donations/Butter.wav"),
        BuiltinVoice("jean", "Jean", "male", "ears/p010/freeform_speech_01_enhanced.wav"),
        BuiltinVoice("cosette", "Cosette", "female", "expresso/ex04-ex02_confused_001_channel1_499s.wav"),
        BuiltinVoice("fantine", "Fantine", "female", "vctk/p244_023_enhanced.wav"),
        BuiltinVoice("eponine", "Eponine", "female", "vctk/p262_023_enhanced.wav"),
        BuiltinVoice("azelma", "Azelma", "female", "vctk/p303_023_enhanced.wav"),
        BuiltinVoice("anna", "Anna", "female", "vctk/p228_023_enhanced.wav"),
        BuiltinVoice("vera", "Vera", "female", "vctk/p229_023_enhanced.wav"),
        BuiltinVoice("charles", "Charles", "male", "vctk/p254_023_enhanced.wav"),
        BuiltinVoice("paul", "Paul", "male", "vctk/p259_023_enhanced.wav"),
        BuiltinVoice("george", "George", "male", "vctk/p315_023_enhanced.wav"),
        BuiltinVoice("mary", "Mary", "female", "vctk/p333_023_enhanced.wav"),
        BuiltinVoice("jane", "Jane", "female", "vctk/p339_023_enhanced.wav"),
        BuiltinVoice("michael", "Michael", "male", "vctk/p360_023_enhanced.wav"),
        BuiltinVoice("eve", "Eve", "female", "vctk/p361_023_enhanced.wav"),
        BuiltinVoice("bill_boerst", "Bill Boerst", "male", "voice-zero/bill_boerst.wav"),
        BuiltinVoice("peter_yearsley", "Peter Yearsley", "male", "voice-zero/peter_yearsley.wav"),
        BuiltinVoice("stuart_bell", "Stuart Bell", "male", "voice-zero/stuart_bell.wav"),
        BuiltinVoice("caro_davy", "Caro Davy", "female", "voice-zero/caro_davy.wav"),
        BuiltinVoice("estelle", "Estelle", "female", native = "fr"),
        BuiltinVoice("giovanni", "Giovanni", "male", native = "it"),
        BuiltinVoice("lola", "Lola", "female", native = "es"),
        BuiltinVoice("juergen", "Jürgen", "male", native = "de"),
        BuiltinVoice("rafael", "Rafael", "male", native = "pt"),
        BuiltinVoice("daan", "Daan", "male", native = "nl"),
    ).map { if (it.native == null) it.copy(native = "en") else it }

    /** Of the many English voices: the audiobook readers, whose clips are clean, steady narration. */
    private val englishPicks = setOf("bill_boerst", "peter_yearsley", "stuart_bell", "caro_davy")

    /** Worth trying first: of an imported model, only its default voice; otherwise the model's default voice and voices speaking their own language. */
    fun isRecommended(spec: BundleSpec, v: BuiltinVoice): Boolean {
        if (spec.imported) return v.key == spec.defaultVoice
        val language = spec.locale.language
        return v.key == spec.defaultVoice || ((v.native ?: language) == language && (v.native != "en" || v.key in englishPicks))
    }

    /** Kyutai voices cloned from their public clips, for models without precomputed voices. */
    private fun kyutaiClip(key: String) = kyutaiVoices.first { it.key == key }.let {
        it.copy(key = "${it.key}_clip", label = "${it.label} (Kyutai clip)", kind = BuiltinVoice.Kind.CLIP, url = clipUrl(it.origin!!))
    }

    /** For models that bring no voices of their own. */
    val starterClips: List<BuiltinVoice> get() = listOf("alba", "marius", "jean", "fantine").map { kyutaiClip(it) }

    private fun kyutai(id: String, title: String, locale: Locale, layers: Int, mb: Int, note: String, default: String) =
        BundleSpec(
            id, title, locale, layers, mb, note, KEVIN.copy(dir = "onnx/$id/"), KEVIN_FILES, KYUTAI_CREDIT,
            kyutaiVoices, default, kyutaiVoices = id,
        )

    /** A retrained model. Version 1 was the one from April, whose built-in voices are different files. */
    private fun fast(id: String, title: String, locale: Locale, note: String, default: String, version: Int = 2) =
        BundleSpec(
            id, title, locale, 6, 145, note, BTXEV3.copy(dir = "$id/"), INT8_FILES,
            "Kyutai Pocket TTS (weights CC BY 4.0); ONNX export by btxev3.",
            kyutaiVoices, default, kyutaiVoices = id, version = version,
        )

    private fun large(id: String, title: String, locale: Locale, default: String) =
        BundleSpec(
            id, title, locale, 24, 440, "Larger model, about 3x slower.", STEPHVAX.copy(dir = "onnx/$id/"), KEVIN_FILES,
            "Kyutai Pocket TTS (weights CC BY 4.0); ONNX export by stephvax with PocketTTS.cpp.",
            kyutaiVoices, default, kyutaiVoices = id, version = 2,
        )

    private val HINDI = HfSource("saryps-labs/pocket-tts-hindi", "6bff9c1e776bb90c68dd05c2467c62d1ecdf1b51", "onnx/")
    private val TAMIL = HfSource("prasadvittaldev/pocket-tts-tamil-onnx-int4", "30a1f0d5953eed95111c867f807f4851f27f2ef0")
    private val TELUGU = HfSource("prasadvittaldev/pocket-tts-telugu-female-syspin", "563ea1739d29a8c203c4be9d8aa23b7e9113fec2", "onnx/")
    private val BASQUE = HfSource("itzune/pocket-tts-basque-onnx", "96344d1108004e22864036a6adb6e6f5b90d484c")
    private val INDONESIAN = HfSource("anak10thn/pocket-tts-indonesian", "382fe85ca848546efb04bf1b7fdba78c6396e2ce", "onnx/")
    private val POLISH = HfSource("shefowl/pocket-tts-polish-6l", "a8630f2a39055d3e5a91acb7922e31bd0c506cfe")
    private val DUTCH = HfSource("lineofflight/pocket-tts-onnx", "ce39866d523c9267070bfbd6a76f6a9d2ae66be5", "onnx/dutch/")

    /** Models the user added from files; kept up to date by [ModelStore]. */
    @Volatile var imported: List<BundleSpec> = emptyList()
        internal set

    val bundles: List<BundleSpec> get() = shipped + imported

    private val shipped = listOf(
        // The first model of a language is its default; see [preferred].
        BundleSpec(
            "english_2026-10_wer_rl", "English (December 2026)", Locale.US, 6, 183,
            "Kyutai's newest English model, trained to misread fewer words. Recommended.",
            STEPHVAX, KEVIN_FILES,
            "Kyutai Pocket TTS (weights CC BY 4.0); ONNX export by stephvax with PocketTTS.cpp.",
            kyutaiVoices, "alba", kyutaiVoices = "english_2026-10_wer_rl",
            kyutaiVoicesRev = "0fc18535ef60b43603130f82832a2b6dbbe6b04b", edition = "December",
        ),
        BundleSpec(
            "english_18m_refl_2026-10", "English (small)", Locale.US, 8, 56,
            "Kyutai's small English model: a quick download that starts speaking sooner.",
            BTXEV3,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow.onnx", "mimi_decoder.onnx", "text_conditioner.onnx", "mimi_encoder_int8.onnx"),
            "Kyutai Pocket TTS 18M (weights CC BY 4.0); ONNX export by btxev3.",
            kyutaiVoices, "alba", kyutaiVoices = "english_18m_refl_2026-10", edition = "small",
        ),
        // Its voices are plain "Alba, English" because apps have saved that name.
        kyutai("english_2026-04", "English (April 2026)", Locale.US, 6, 185, "Kyutai's earlier English model, for phones that already use it.", "alba"),
        fast("german", "Deutsch", Locale.GERMANY, "German, fast 6-layer model.", "juergen"),
        large("german_24l", "Deutsch (24 layers)", Locale.GERMANY, "juergen"),
        fast("french", "Français", Locale.FRANCE, "French, fast 6-layer model.", "estelle", version = 1),
        large("french_24l", "Français (24 layers)", Locale.FRANCE, "estelle"),
        fast("spanish", "Español", Locale("es", "ES"), "Spanish, fast 6-layer model.", "lola"),
        large("spanish_24l", "Español (24 layers)", Locale("es", "ES"), "lola"),
        fast("italian", "Italiano", Locale.ITALY, "Italian, fast 6-layer model.", "giovanni"),
        large("italian_24l", "Italiano (24 layers)", Locale.ITALY, "giovanni"),
        fast("portuguese", "Português", Locale("pt", "BR"), "Portuguese, fast 6-layer model.", "rafael"),
        large("portuguese_24l", "Português (24 layers)", Locale("pt", "BR"), "rafael"),
        BundleSpec(
            "dutch", "Nederlands", Locale("nl", "NL"), 6, 175,
            "Kyutai's Dutch model. Built-in voices only: this export has no voice encoder.",
            DUTCH,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow.onnx", "mimi_decoder.onnx", "text_conditioner.onnx"),
            "Kyutai Pocket TTS Dutch (weights CC BY 4.0); ONNX export by lineofflight.",
            kyutaiVoices, "daan", kyutaiVoices = "dutch",
        ),
        BundleSpec(
            "polish", "Polski", Locale("pl", "PL"), 6, 146,
            "Community model by shefowl. Slow, clear voices work best with it.",
            BTXEV3.copy(dir = "polish-shefowl/"), INT8_FILES,
            "Pocket TTS Polish by shefowl (CC BY 4.0), based on Kyutai Pocket TTS; ONNX export by btxev3. Lektorka: CML-TTS (CC BY 4.0).",
            listOf(
                BuiltinVoice("lektorka", "Lektorka", "female", kind = BuiltinVoice.Kind.CLIP, url = POLISH.url("reference.wav")),
                kyutaiClip("alba"), kyutaiClip("marius"), kyutaiClip("jean"), kyutaiClip("fantine"),
            ),
            "lektorka",
        ),
        BundleSpec(
            "hindi", "हिन्दी (Hindi)", Locale("hi", "IN"), 6, 240,
            "Community model by Saryps Labs, trained on 930 h of AI4Bharat speech. Plain text without punctuation works best.",
            HINDI,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow_int8.onnx", "mimi_decoder_int8.onnx", "text_conditioner.onnx", "mimi_encoder.onnx"),
            "Pocket TTS Hindi by Saryps Labs, based on Kyutai Pocket TTS, trained with AI4Bharat IndicVoices and Kathbath data (CC BY 4.0). ONNX conversion by Jim Grimsby Jr.",
            listOf(kyutaiClip("alba"), kyutaiClip("marius"), kyutaiClip("jean"), kyutaiClip("fantine")),
            "alba_clip",
            overrides = """{"eos_threshold": -1.0}""",
        ),
        BundleSpec(
            "tamil", "தமிழ் (Tamil)", Locale("ta", "IN"), 6, 110,
            "Community model by Prasad Vittaldev, 4-bit quantised.",
            TAMIL,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int4.onnx", "flow_lm_flow_int8.onnx", "mimi_decoder_int8.onnx", "text_conditioner.onnx", "mimi_encoder_int8.onnx"),
            "Pocket TTS Tamil by Prasad Vittaldev (CC BY 4.0), based on Kyutai Pocket TTS.",
            listOf(BuiltinVoice("geetha", "Geetha", "female", kind = BuiltinVoice.Kind.CLIP, url = TAMIL.url("sample_geetha.wav"))),
            "geetha",
        ),
        BundleSpec(
            "telugu", "తెలుగు (Telugu)", Locale("te", "IN"), 6, 130,
            "Community model by Prasad Vittaldev, 4-bit. One fixed female voice: cloning does not change it.",
            TELUGU,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int4.onnx", "flow_lm_main_int4.onnx.data", "flow_lm_flow_int8.onnx", "mimi_decoder_int8.onnx", "text_conditioner.onnx", "mimi_encoder.onnx"),
            "Pocket TTS Telugu (syspin_female) by Prasad Vittaldev (MIT), based on Kyutai Pocket TTS.",
            listOf(BuiltinVoice("syspin", "Syspin", "female", kind = BuiltinVoice.Kind.CLIP, url = HfSource(TELUGU.repo, TELUGU.rev).url("voice_prompt.wav"))),
            "syspin",
        ),
        // After the models of one language, which stay the default where they are installed.
        BundleSpec(
            "indic", "Indian languages", Locale("hi", "IN"), 6, 146,
            "Hindi, Marathi, Tamil, Telugu, Kannada and Malayalam in one model, also mixed with English. Community model by Thanushttk. Malayalam is its weakest language.",
            BTXEV3.copy(dir = "indic-thanushttk/"), INT8_FILES,
            "Pocket TTS Multilingual by Thanushttk (CC BY 4.0), based on Kyutai Pocket TTS; ONNX export by btxev3. Voice prompts: Prasad Vittaldev's Tamil (CC BY 4.0) and Telugu (MIT) models, Kyutai.",
            listOf(
                BuiltinVoice("geetha", "Geetha", "female", kind = BuiltinVoice.Kind.CLIP, url = TAMIL.url("sample_geetha.wav")),
                BuiltinVoice("syspin", "Syspin", "female", kind = BuiltinVoice.Kind.CLIP, url = HfSource(TELUGU.repo, TELUGU.rev).url("voice_prompt.wav")),
                kyutaiClip("alba"), kyutaiClip("marius"), kyutaiClip("jean"), kyutaiClip("fantine"),
            ),
            "geetha", edition = "multilingual",
            alsoSpeaks = listOf("mr", "ta", "te", "kn", "ml").map { Locale(it, "IN") },
        ),
        BundleSpec(
            "basque", "Euskara (Basque)", Locale("eu", "ES"), 6, 185,
            "Community model by itzune, with five voices.",
            BASQUE, KEVIN_FILES,
            "Pocket TTS Basque by itzune (CC BY 4.0), based on Kyutai Pocket TTS. Voices: HiTZ-Aholab corpus and BSSD voice bank.",
            listOf(
                BuiltinVoice("maider", "Maider", "female", kind = BuiltinVoice.Kind.REPO_STATE, url = BASQUE.url("voices/Maider.safetensors")),
                BuiltinVoice("antton", "Antton", "male", kind = BuiltinVoice.Kind.REPO_STATE, url = BASQUE.url("voices/Antton.safetensors")),
                BuiltinVoice("nahia", "Nahia", "female", kind = BuiltinVoice.Kind.REPO_STATE, url = BASQUE.url("voices/Nahia.safetensors")),
                BuiltinVoice("ane", "Ane", "female", kind = BuiltinVoice.Kind.REPO_STATE, url = BASQUE.url("voices/Ane.safetensors")),
                BuiltinVoice("aitor", "Aitor", "male", kind = BuiltinVoice.Kind.REPO_STATE, url = BASQUE.url("voices/Aitor.safetensors")),
            ),
            "maider",
        ),
        BundleSpec(
            "indonesian", "Bahasa Indonesia", Locale("id", "ID"), 6, 165,
            "Community model by anak10thn, with four Common Voice speakers.",
            INDONESIAN,
            listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow_int8.onnx", "mimi_decoder_int8.onnx", "text_conditioner.onnx", "mimi_encoder.onnx"),
            "Pocket TTS Indonesian by anak10thn (CC BY 4.0), based on Kyutai Pocket TTS. Voice prompts: Mozilla Common Voice (CC0).",
            listOf("19961910", "20954552", "20954811", "22918082").mapIndexed { i, n ->
                BuiltinVoice("cv$n", "Suara ${i + 1}", "Common Voice", kind = BuiltinVoice.Kind.CLIP,
                    url = HfSource(INDONESIAN.repo, INDONESIAN.rev).url("voices/common_voice_id_$n.mp3"))
            },
            "cv19961910",
            overrides = """{"eos_threshold": -6.0}""",
        ),
    )

    fun bundle(id: String) = bundles.firstOrNull { it.id == id }

    /**
     * Of [installed] models of one language, the one Android speaks with: the user's [choice], else
     * the first six-layer one listed. Smaller and larger models are only the default on their own,
     * and so are models that speak [language] besides their main one, and imported ones.
     */
    fun preferred(installed: List<BundleSpec>, choice: String?, language: String? = null): BundleSpec? =
        installed.firstOrNull { it.id == choice } ?: installed.minWithOrNull(
            compareBy<BundleSpec> { it.imported }.thenBy { language != null && it.locale.language != language }.thenBy { it.layers }.thenBy { bundles.indexOf(it) },
        )

    /** A Kyutai voice by key (used for "clone from Kyutai's library"). */
    fun builtin(key: String) = kyutaiVoices.firstOrNull { it.key == key }

    fun defaultVoiceFor(bundle: String): String = bundle(bundle)?.defaultVoice ?: "alba"

    /** URL of a model's built-in voice file. */
    fun voiceUrl(spec: BundleSpec, v: BuiltinVoice): String = when (v.kind) {
        BuiltinVoice.Kind.KYUTAI_STATE ->
            "https://huggingface.co/$VOICES_REPO/resolve/${spec.kyutaiVoicesRev}/languages/${spec.kyutaiVoices ?: spec.id}/embeddings/${v.key}.safetensors"
        else -> v.url!!
    }

    fun sampleText(bundle: String): String = bundle(bundle).let { it?.sampleText ?: sampleTextIn(it?.locale?.language ?: "en") }

    fun sampleTextIn(language: String): String = when (language) {
        "de" -> "Hallo! Ich bin Pocket TTS und laufe direkt auf deinem Telefon."
        "fr" -> "Bonjour ! Je suis Pocket TTS et je fonctionne directement sur votre téléphone."
        "es" -> "¡Hola! Soy Pocket TTS y funciono directamente en tu teléfono."
        "it" -> "Ciao! Sono Pocket TTS e funziono direttamente sul tuo telefono."
        "pt" -> "Olá! Eu sou o Pocket TTS e funciono diretamente no seu telefone."
        "pl" -> "Cześć! Jestem Pocket TTS i działam w całości na twoim telefonie."
        "nl" -> "Hallo! Ik ben Pocket TTS en ik draai helemaal op je telefoon."
        "hi" -> "नमस्ते मैं पॉकेट टीटीएस हूँ और मैं पूरी तरह आपके फ़ोन पर चलता हूँ"
        "mr" -> "नमस्कार. मी पॉकेट टीटीएस आहे आणि मी पूर्णपणे तुमच्या फोनवर चालतो."
        "ta" -> "வணக்கம். நான் பாக்கெட் டிடிஎஸ், உங்கள் தொலைபேசியிலேயே இயங்குகிறேன்."
        "te" -> "నమస్కారం. నేను పాకెట్ టీటీఎస్, పూర్తిగా మీ ఫోన్‌లోనే పనిచేస్తాను."
        "kn" -> "ನಮಸ್ಕಾರ. ನಾನು ಪಾಕೆಟ್ ಟಿಟಿಎಸ್, ಸಂಪೂರ್ಣವಾಗಿ ನಿಮ್ಮ ಫೋನ್‌ನಲ್ಲೇ ಕೆಲಸ ಮಾಡುತ್ತೇನೆ."
        "ml" -> "നമസ്കാരം. ഞാൻ പോക്കറ്റ് ടിടിഎസ്, പൂർണ്ണമായും നിങ്ങളുടെ ഫോണിൽ പ്രവർത്തിക്കുന്നു."
        "eu" -> "Kaixo! Pocket TTS naiz, eta zure telefonoan bertan nabil."
        "id", "in" -> "Halo! Saya Pocket TTS, dan saya berjalan sepenuhnya di ponsel Anda."
        else -> "Hello! I'm Pocket TTS, running entirely on your phone. No internet needed."
    }

    /** Phonetically varied text used when deriving a voice from another one. */
    fun referenceText(bundle: String): String = bundle(bundle).let { it?.sampleText ?: referenceTextIn(it?.locale?.language ?: "en") }

    private fun referenceTextIn(language: String): String = when (language) {
        "de" -> "Der schnelle braune Fuchs springt über den faulen Hund. Wie geht es dir heute? Ich freue mich, dich zu hören."
        "fr" -> "Le vif renard brun saute par-dessus le chien paresseux. Comment allez-vous aujourd'hui ? Je suis ravi de vous entendre."
        "es" -> "El veloz zorro marrón salta sobre el perro perezoso. ¿Cómo estás hoy? Me alegra mucho escucharte."
        "it" -> "La veloce volpe marrone salta sopra il cane pigro. Come stai oggi? Sono felice di sentirti."
        "pt" -> "A rápida raposa marrom salta sobre o cão preguiçoso. Como você está hoje? Fico feliz em ouvir você."
        "pl" -> "Dzisiaj jest piękna pogoda, a na rynku jest dużo ludzi. Jak się masz? Bardzo się cieszę, że mogę z tobą porozmawiać."
        "nl" -> "De snelle bruine vos springt over de luie hond. Hoe gaat het vandaag met je? Ik ben blij je te horen."
        "hi" -> "आज मौसम बहुत सुहावना है और बाज़ार में काफ़ी भीड़ है आप कैसे हैं मुझे आपसे बात करके बहुत खुशी हुई"
        "ta" -> "இன்று வானிலை மிகவும் இனிமையாக இருக்கிறது. நீங்கள் எப்படி இருக்கிறீர்கள்? உங்களுடன் பேசுவதில் மகிழ்ச்சி."
        "te" -> "ఈ రోజు వాతావరణం చాలా బాగుంది. మీరు ఎలా ఉన్నారు? మీతో మాట్లాడటం చాలా సంతోషంగా ఉంది."
        "eu" -> "Gaur eguraldi ederra dago eta merkatuan jende asko dago. Zer moduz zaude? Pozten naiz zurekin hitz egiteaz."
        "id", "in" -> "Hari ini cuacanya sangat cerah dan pasar sangat ramai. Apa kabar? Saya senang sekali bisa berbicara dengan Anda."
        else -> "The quick brown fox jumps over the lazy dog. How are you doing today? I'm really glad to hear from you, it has been a while."
    }
}
