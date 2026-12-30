package dev.pockettts.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Smoke-tests community language bundles (different exporters and manifest styles) end to end.
 * Needs POCKET_TTS_MODELS pointing at a folder with one sub-folder per bundle; missing ones are skipped.
 */
class MultiBundleTest {
    private val root = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let(::File)

    private class Case(val dir: String, val voice: String, val text: String, val overrides: String? = null)

    private val cases = listOf(
        Case("english_18m_refl_2026-10", "voices/alba.safetensors", "Hello! It's 7:45, and you have 3 new messages. The meeting moved to 2026."),
        Case("english_18m_refl_2026-10", "voices/marius.safetensors", "Hello! It's 7:45, and you have three new messages."),
        Case("english_2026-10_wer_rl", "voices/alba.safetensors", "Hello! It's 7:45, and you have 3 new messages. The meeting moved to 2026."),
        Case("english_2026-10_wer_rl", "voices/marius.safetensors", "Hello! It's 7:45, and you have three new messages."),
        Case("hindi", "../english_2026-04/casual.wav", "आज का दिन बहुत अच्छा है। मैं आपकी कैसे मदद कर सकता हूँ", """{"eos_threshold": -1.0}"""),
        Case("hindi", "../english_2026-04/casual.wav", "आज मौसम बहुत सुहावना है और बाज़ार में काफ़ी भीड़ है आप कैसे हैं मुझे आपसे बात करके बहुत खुशी हुई", """{"eos_threshold": -1.0}"""),
        Case("tamil", "sample_geetha.wav", "வணக்கம். இன்று வானிலை மிகவும் நன்றாக இருக்கிறது."),
        Case("telugu", "voice_prompt.wav", "నమస్కారం. ఈ రోజు వాతావరణం చాలా బాగుంది."),
        Case("basque", "Maider.safetensors", "Kaixo. Gaur eguraldi ona dago eta kalera aterako naiz."),
        Case("indonesian", "../english_2026-04/casual.wav", "Selamat pagi. Ini model sintesis suara bahasa Indonesia."),
        Case("polish", "clips/reference.wav", "Dzień dobry, masz trzy nowe wiadomości. Spotkanie zaczyna się o dziesiątej."),
        Case("czech", "voices/alba.bin", "Dobrý den, máte tři nové zprávy. Schůzka začíná v deset hodin."),
        Case("german", "voices/juergen.safetensors", "Guten Morgen! Es ist 7 Uhr 45, und du hast drei neue Nachrichten."),
        Case("german_24l", "voices/juergen.safetensors", "Guten Morgen! Es ist 7 Uhr 45, und du hast drei neue Nachrichten."),
        Case("french", "voices/estelle.safetensors", "Bonjour ! Vous avez trois nouveaux messages « importants » : lisez-les."),
        Case("spanish", "voices/lola.safetensors", "¡Buenos días! ¿Quieres leer los tres mensajes nuevos?"),
        Case("italian", "voices/giovanni.safetensors", "Buongiorno! Hai tre nuovi messaggi da leggere."),
        Case("portuguese", "voices/rafael.safetensors", "Bom dia! Você tem três novas mensagens para ler."),
        Case("indic", "clips/geetha.wav", "नमस्ते। आज का plan बहुत simple है, आप कैसे हैं?"),
        Case("indic", "clips/geetha.wav", "வணக்கம். இன்று வானிலை மிகவும் நன்றாக இருக்கிறது."),
        Case("indic", "clips/syspin.wav", "నమస్కారం. ఈ రోజు వాతావరణం చాలా బాగుంది."),
        Case("indic", "clips/syspin.wav", "नमस्कार. आज हवामान खूप छान आहे आणि मी बाहेर जात आहे."),
        Case("indic", "clips/geetha.wav", "ನಮಸ್ಕಾರ. ಇಂದು ಹವಾಮಾನ ತುಂಬಾ ಚೆನ್ನಾಗಿದೆ."),
        Case("dutch", "daan.safetensors", "Hallo, dit is een test van de Nederlandse stem."),
    )

    @Test
    fun everyBundleSpeaks() {
        assumeTrue(root?.isDirectory == true)
        val out = File("build/test-out").apply { mkdirs() }
        for (c in cases) {
            val dir = File(root, c.dir)
            if (!File(dir, "bundle.json").exists()) { println("SKIP ${c.dir}"); continue }
            c.overrides?.let { File(dir, BundleConfig.OVERRIDES_FILE).writeText(it) }
            PocketTtsEngine(dir).use { eng ->
                val vf = File(dir, c.voice)
                val prompt = if (vf.name.endsWith(".wav")) eng.encodeVoice(Wav.read(vf)) else VoicePrompt.load(vf)
                eng.conditionVoice(prompt).use { v ->
                    val (audio, stats) = eng.synthesizeToAudio(c.text, v, SynthesisParams(seed = c.text.hashCode().toLong()))
                    println("BUNDLE ${c.dir}: kv=${eng.kvCacheLength} load=${eng.loadMs}ms ${"%.2f".format(stats.audioSeconds)}s audio, ${stats.frames} frames, ${"%.2f".format(stats.speedFactor)}x, chunks=${eng.planChunks(c.text).map { it.text }}")
                    Wav.write(File(out, "lang_${c.dir}_${c.text.hashCode().toUInt()}.wav"), audio)
                    check(stats.audioSeconds in 0.8..20.0) { "${c.dir}: implausible duration ${stats.audioSeconds}" }
                }
            }
        }
    }
}
