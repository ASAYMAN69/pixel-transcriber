package com.asayman69.pixeltranscriber

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Streaming linear resampler: mono samples in, [outputRate] samples out.
 * Stateful across chunks so long files never need to sit in memory.
 * Pure Kotlin (no Android types) so it is unit-testable on the JVM.
 */
class LinearResampler(
    val inputRate: Int,
    val outputRate: Int = 16_000,
) {
    private var carry = FloatArray(0)
    private var phase = 0.0 // index into (carry + current chunk)

    fun process(monoInput: FloatArray): FloatArray {
        if (monoInput.isEmpty()) return FloatArray(0)
        val combined = if (carry.isEmpty()) monoInput else carry + monoInput
        val step = inputRate.toDouble() / outputRate.toDouble()
        val out = ArrayList<Float>()
        var pos = phase
        val lastIndex = (combined.size - 1).toDouble()
        while (pos <= lastIndex) {
            val i = floor(pos).toInt()
            val frac = (pos - i).toFloat()
            val a = combined[i]
            val b = if (i + 1 < combined.size) combined[i + 1] else a
            out.add(a + (b - a) * frac)
            pos += step
        }
        if (out.isEmpty()) {
            // Next output needs samples from a future chunk: keep everything.
            carry = combined
            // phase unchanged (still relative to combined start).
        } else {
            // Keep only the final sample: the next output position lies at
            // or after it, and interpolation for it needs at most that
            // sample plus future ones.
            val keepFrom = combined.size - 1
            carry = floatArrayOf(combined[keepFrom])
            phase = pos - keepFrom.toDouble()
        }
        return out.toFloatArray()
    }

    /** Flush any trailing sample held back for interpolation. */
    fun flush(): FloatArray {
        if (carry.isEmpty()) return FloatArray(0)
        val result = floatArrayOf(carry[0])
        carry = FloatArray(0)
        phase = 0.0
        return result
    }
}

/** Writes a canonical 44-byte-header PCM16 WAV file to [file], streamed. */
class WavWriter(file: File) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes = 0L
    var sampleCount = 0L
        private set

    init {
        raf.setLength(0)
        raf.write(wavHeader(dataBytes = 0, sampleRate = SAMPLE_RATE))
    }

    fun writeSamples(samples: FloatArray) {
        if (samples.isEmpty()) return
        val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = s.coerceIn(-1f, 1f)
            bytes.putShort((clamped * 32767f).toInt().toShort())
        }
        bytes.rewind()
        raf.write(bytes.array())
        dataBytes += samples.size * 2L
        sampleCount += samples.size
    }

    fun finish() {
        raf.seek(0)
        raf.write(wavHeader(dataBytes = dataBytes, sampleRate = SAMPLE_RATE))
        raf.close()
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        fun wavHeader(dataBytes: Long, sampleRate: Int = SAMPLE_RATE): ByteArray {
            val out = ByteArray(44)
            val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            fun ascii(offset: Int, s: String) {
                for (i in s.indices) out[offset + i] = s[i].code.toByte()
            }
            ascii(0, "RIFF")
            buf.putInt(4, (36 + dataBytes).toInt())
            ascii(8, "WAVE")
            ascii(12, "fmt ")
            buf.putInt(16, 16) // fmt chunk size
            buf.putShort(20, 1) // PCM
            buf.putShort(22, 1) // mono
            buf.putInt(24, sampleRate)
            buf.putInt(28, sampleRate * 2) // byte rate
            buf.putShort(32, 2) // block align
            buf.putShort(34, 16) // bits per sample
            ascii(36, "data")
            buf.putInt(40, dataBytes.toInt())
            return out
        }
    }
}

/**
 * Extracts audio from any Android-decodable audio/video file to a
 * 16 kHz mono PCM16 WAV at [outputWav], using MediaExtractor + MediaCodec.
 * Everything is streamed chunk-by-chunk to disk: no whole-file RAM use.
 * No FFmpeg is bundled (per spec); container/codec support is exactly
 * Android MediaCodec's support on the device.
 */
object AudioExtractor {

    fun extract(
        input: File,
        outputWav: File,
        onProgress: (fraction: Float?) -> Unit = {},
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writer: WavWriter? = null
        try {
            extractor.setDataSource(input.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = format
                    break
                }
            }
            check(trackIndex >= 0) {
                "This file has no audio track that Android can read. " +
                    "Try a different file."
            }
            val format = trackFormat!!
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            extractor.selectTrack(trackIndex)

            var sampleRate = format.getIntegerOrDefault(
                MediaFormat.KEY_SAMPLE_RATE, 44_100
            )
            var channels = format.getIntegerOrDefault(
                MediaFormat.KEY_CHANNEL_COUNT, 1
            )
            var encoding = format.getIntegerOrDefault(
                MediaFormat.KEY_PCM_ENCODING,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val trackDurationUs = format.getLongOrDefault(
                MediaFormat.KEY_DURATION, -1L
            )

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            writer = WavWriter(outputWav)
            val resampler = LinearResampler(inputRate = sampleRate)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            fun handleOutput(buffer: ByteBuffer, size: Int, endOfStream: Boolean) {
                if (size <= 0) {
                    if (endOfStream) {
                        val tail = resampler.flush()
                        writer?.writeSamples(tail)
                    }
                    return
                }
                val mono = decodeToMono(buffer, size, channels, encoding)
                val resampled = resampler.process(mono)
                writer?.writeSamples(resampled)
                if (endOfStream) {
                    val tail = resampler.flush()
                    writer?.writeSamples(tail)
                }
            }

            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)!!
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(
                                inputIndex, 0, sampleSize,
                                extractor.sampleTime, 0
                            )
                            if (trackDurationUs > 0 && extractor.sampleTime > 0) {
                                onProgress(
                                    (extractor.sampleTime.toFloat() /
                                        trackDurationUs.toFloat()).coerceIn(0f, 1f)
                                )
                            }
                            extractor.advance()
                        }
                    }
                }

                val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)
                when (outputIndex) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = decoder.outputFormat
                        sampleRate = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE, sampleRate
                        )
                        channels = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT, channels
                        )
                        encoding = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING, encoding
                        )
                        // NOTE: resampler was created with the track rate;
                        // decoders almost always report the same rate here.
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone && writer != null &&
                            writer.sampleCount == 0L
                        ) {
                            // Decoder produced nothing at all.
                            // Loop breaks below only on EOS output.
                        }
                    }
                    else -> if (outputIndex >= 0) {
                        val outBuffer = decoder.getOutputBuffer(outputIndex)!!
                        val eos = info.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        handleOutput(outBuffer, info.size, eos)
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (eos) outputDone = true
                    }
                }
            }
            onProgress(1f)
        } catch (e: IllegalStateException) {
            throw e // already a plain-language message from check() above
        } catch (e: Exception) {
            throw IllegalStateException(
                "Could not decode the audio in this file. " +
                    "Android on this device may not support this " +
                    "container/codec. (${e.javaClass.simpleName}: ${e.message})",
                e
            )
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            try { writer?.finish() } catch (_: Exception) { }
            try { extractor.release() } catch (_: Exception) { }
        }
    }

    private fun decodeToMono(
        buffer: ByteBuffer,
        size: Int,
        channels: Int,
        encoding: Int,
    ): FloatArray {
        buffer.rewind()
        val safeChannels = channels.coerceAtLeast(1)
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = FloatArray(size / 4)
                buffer.order(ByteOrder.nativeOrder())
                buffer.asFloatBuffer().apply { rewind() }.get(floats)
                downmix(floats, safeChannels)
            }
            AudioFormat.ENCODING_PCM_16BIT -> {
                val count = size / 2
                val shorts = ShortArray(count)
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                buffer.asShortBuffer().apply { rewind() }.get(shorts)
                val floats = FloatArray(count) { shorts[it] / 32768f }
                downmix(floats, safeChannels)
            }
            else -> throw IllegalStateException(
                "Unsupported decoded audio format (encoding=$encoding)."
            )
        }
    }

    private fun downmix(interleaved: FloatArray, channels: Int): FloatArray {
        if (channels <= 1) return interleaved
        val frames = interleaved.size / channels
        val mono = FloatArray(frames)
        for (frame in 0 until frames) {
            var sum = 0f
            for (ch in 0 until channels) {
                sum += interleaved[frame * channels + ch]
            }
            mono[frame] = sum / channels
        }
        return mono
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default

    private fun MediaFormat.getLongOrDefault(key: String, default: Long): Long =
        if (containsKey(key)) getLong(key) else default
}
