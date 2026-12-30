package dev.pockettts.android.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import dev.pockettts.core.Audio
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Streams float PCM to the speaker as it is generated. */
class PcmPlayer(private val sampleRate: Int = 24000) {
    private val track: AudioTrack
    @Volatile private var stopped = false
    private var written = 0L

    init {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setBufferSizeInBytes(max(min, sampleRate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
    }

    fun write(pcm: FloatArray) {
        if (stopped || pcm.isEmpty()) return
        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        written += pcm.size
    }

    /** Blocks until everything written has been played, or [stop] is called or [isCancelled]. */
    fun drain(isCancelled: () -> Boolean = { false }) {
        val deadline = System.currentTimeMillis() + written * 1000 / sampleRate + 2000
        while (!stopped && !isCancelled() && track.playbackHeadPosition.toLong() and 0xffffffffL < written && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { track.pause(); track.flush(); track.stop() }
        track.release()
    }

    /** Plays a whole clip, blocking. */
    companion object {
        fun playBlocking(audio: Audio, isCancelled: () -> Boolean = { false }) {
            val p = PcmPlayer(audio.sampleRate)
            try {
                var i = 0
                val step = audio.sampleRate / 10
                while (i < audio.samples.size && !isCancelled()) {
                    val n = minOf(step, audio.samples.size - i)
                    p.write(audio.samples.copyOfRange(i, i + n)); i += n
                }
                p.drain(isCancelled)
            } finally {
                p.stop()
            }
        }
    }
}

/** Records mono speech from the microphone. Requires RECORD_AUDIO. */
class VoiceRecorder(private val sampleRate: Int = 24000) {
    @Volatile private var running = false

    /**
     * Records until [stop] is called or [maxSeconds] elapse, reporting an input level (0..1)
     * roughly 20 times per second.
     */
    @SuppressLint("MissingPermission")
    fun record(maxSeconds: Int, onLevel: (Float, Float) -> Unit): Audio {
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, sampleRate))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
        val out = FloatArray(sampleRate * maxSeconds)
        var count = 0
        val buf = ShortArray(sampleRate / 20)
        running = true
        rec.startRecording()
        try {
            while (running && count < out.size) {
                val n = minOf(rec.read(buf, 0, buf.size), out.size - count)
                if (n <= 0) continue
                var s = 0.0
                for (i in 0 until n) {
                    val v = buf[i] / 32768f
                    out[count++] = v; s += v * v
                }
                onLevel(sqrt(s / n).toFloat(), count.toFloat() / sampleRate)
            }
        } finally {
            running = false
            rec.stop(); rec.release()
        }
        return Audio(out.copyOf(count), sampleRate)
    }

    fun stop() { running = false }
}

/** Decodes any audio file Android can read (wav, mp3, m4a, ogg, flac, ...) to mono float. */
object AudioDecoder {
    fun decode(context: Context, uri: Uri, maxSeconds: Double = 60.0): Audio {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: error("No audio track found")
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val pcm = ByteArrayOutputStream()
        var floatPcm = false
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        val maxBytes = (maxSeconds * rate * channels * 4).toLong()
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || pcm.size() > maxBytes) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) floatPcm = of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    oi >= 0 -> {
                        val ob = codec.getOutputBuffer(oi)!!
                        val bytes = ByteArray(info.size)
                        ob.position(info.offset); ob.get(bytes)
                        pcm.write(bytes)
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
        val raw = java.nio.ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        val frames = raw.remaining() / ((if (floatPcm) 4 else 2) * channels)
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) acc += if (floatPcm) raw.getFloat((f * channels + c) * 4) else raw.getShort((f * channels + c) * 2) / 32768f
            out[f] = acc / channels
        }
        return Audio(out, rate)
    }

    fun peak(a: FloatArray): Float { var m = 0f; for (v in a) m = max(m, abs(v)); return m }
}
