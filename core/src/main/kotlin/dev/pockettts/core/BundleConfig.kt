package dev.pockettts.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File

/** How a recurrent state tensor of an exported ONNX graph is laid out and initialised. */
data class StateEntry(
    val index: Int,
    val inputName: String,
    val outputName: String,
    val module: String,
    val key: String,
    val dtype: String,
    val fill: String,
    val shape: LongArray,
) {
    val elementCount: Long get() = shape.fold(1L) { a, b -> a * b }
}

/**
 * Metadata of an ONNX bundle (`bundle.json`), as produced by the pocket-tts ONNX exporter
 * (schema version 2). One bundle = one language model.
 */
data class BundleConfig(
    val bundleName: String,
    val language: String,
    val sampleRate: Int,
    val frameRate: Double,
    val samplesPerFrame: Int,
    val latentDim: Int,
    val conditioningDim: Int,
    val padWithSpacesForShortInputs: Boolean,
    val removeSemicolons: Boolean,
    val recommendedFramesAfterEos: Int?,
    val maxTokenPerChunk: Int,
    val insertBosBeforeVoice: Boolean,
    val bosBeforeVoiceFile: String?,
    val tokenizerFile: String,
    val predefinedVoices: List<String>,
    val flowLmState: List<StateEntry>,
    val mimiState: List<StateEntry>,
    /** Whether sentences get a final period added (some community models were trained without punctuation). */
    val appendTerminalPunctuation: Boolean = true,
    /** Model-specific sampling defaults; null = engine defaults. */
    val eosThreshold: Float? = null,
    val defaultTemperature: Float? = null,
    val lsdSteps: Int? = null,
    val sampler: Sampler = Sampler.FLOW,
    /** Positions the transformer was trained for, given by exports whose cache grows as it fills. */
    val maxPositions: Int? = null,
    /** Characters the training data lacks and what to say instead; null = [TextProcessor.replacementsFor]. */
    val replaceCharacters: Map<String, String>? = null,
) {
    /** How the sampler head turns noise into a frame. */
    enum class Sampler {
        /** The head gives a direction, followed in one or more steps. */
        FLOW,
        /** The head gives the frame itself, in one step ("drifting"). */
        DIRECT,
    }

    /** The transformer's cache starts empty and gets longer with every frame. */
    val hasGrowingCache: Boolean get() = flowLmState.firstOrNull { it.key == "cache" }?.shape?.getOrNull(2) == 0L

    /** Number of positions of the transformer KV cache, which bounds voice + text + audio frames. */
    val kvCacheLength: Int
        get() = flowLmState.firstOrNull { it.key == "cache" }?.shape?.getOrNull(2)?.toInt()?.takeIf { it > 0 } ?: maxPositions ?: 1000

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Optional sidecar written by the app with per-model tuning that `bundle.json` lacks. */
        const val OVERRIDES_FILE = "pocket_overrides.json"

        fun load(file: File): BundleConfig {
            val overrides = File(file.parentFile, OVERRIDES_FILE).takeIf { it.exists() }?.readText()
            return parse(file.readText(), overrides)
        }

        fun parse(text: String, overridesJson: String? = null): BundleConfig {
            val base = json.parseToJsonElement(text).jsonObject
            val extra = overridesJson?.let { json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
            val o = JsonObject(base + extra)
            return BundleConfig(
                bundleName = o.str("bundle_name") ?: o.str("language") ?: "unknown",
                language = o.str("language") ?: o.str("bundle_name") ?: "unknown",
                sampleRate = o.int("sample_rate") ?: 24000,
                frameRate = o.double("frame_rate") ?: 12.5,
                samplesPerFrame = o.int("samples_per_frame") ?: 1920,
                latentDim = o.int("latent_dim") ?: 32,
                conditioningDim = o.int("conditioning_dim") ?: 1024,
                padWithSpacesForShortInputs = o.bool("pad_with_spaces_for_short_inputs") ?: false,
                removeSemicolons = o.bool("remove_semicolons") ?: false,
                recommendedFramesAfterEos = o.int("model_recommended_frames_after_eos"),
                maxTokenPerChunk = o.int("max_token_per_chunk") ?: 50,
                insertBosBeforeVoice = o.bool("insert_bos_before_voice") ?: false,
                bosBeforeVoiceFile = o.str("bos_before_voice_file"),
                tokenizerFile = o.str("tokenizer_file") ?: "tokenizer.model",
                predefinedVoices = (o["predefined_voices"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                flowLmState = parseManifest(o["flow_lm_state_manifest"]),
                mimiState = parseManifest(o["mimi_state_manifest"]),
                appendTerminalPunctuation = o.bool("append_terminal_punctuation") ?: true,
                eosThreshold = o.double("eos_threshold")?.toFloat(),
                defaultTemperature = o.double("default_temperature")?.toFloat(),
                lsdSteps = o.int("lsd_steps"),
                sampler = when (val type = o.str("flow_type")) {
                    null, "lsd" -> Sampler.FLOW
                    "drifting" -> Sampler.DIRECT
                    else -> error("This model needs a newer version of the app (sampler $type)")
                },
                maxPositions = o.int("flow_lm_max_positions"),
                replaceCharacters = (o["replace_characters"] as? JsonObject)?.mapValues { (_, v) -> (v as JsonPrimitive).content },
            )
        }

        private fun parseManifest(e: JsonElement?): List<StateEntry> {
            if (e == null || e is JsonNull) return emptyList()
            return e.jsonArray.map { item ->
                val m = item.jsonObject
                StateEntry(
                    index = m.int("index") ?: error("state entry without index"),
                    inputName = m.str("input_name") ?: error("state entry without input_name"),
                    outputName = m.str("output_name") ?: error("state entry without output_name"),
                    module = m.str("module") ?: "",
                    key = m.str("key") ?: "",
                    dtype = m.str("dtype") ?: "float32",
                    fill = m.str("fill") ?: "zeros",
                    shape = m["shape"]!!.jsonArray.map { (it as JsonPrimitive).longOrNull ?: 0L }.toLongArray(),
                )
            }.sortedBy { it.index }
        }

        private fun JsonObject.prim(k: String): JsonPrimitive? = this[k] as? JsonPrimitive
        private fun JsonObject.str(k: String) = prim(k)?.takeIf { it.isString }?.content
        private fun JsonObject.int(k: String) = prim(k)?.intOrNull
        private fun JsonObject.double(k: String) = prim(k)?.doubleOrNull
        private fun JsonObject.bool(k: String) = prim(k)?.booleanOrNull
    }
}
