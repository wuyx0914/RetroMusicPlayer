/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 * the Free Software Foundation either version 3 of the License, or (at your
 * option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR
 * A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */

package code.name.monkey.retromusic.lyrics

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import code.name.monkey.retromusic.extensions.uri
import code.name.monkey.retromusic.model.Song
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

private const val SAMPLE_RATE = 16000

/**
 * Turns the speech in a song into LRC text on the device with sherpa-onnx.
 *
 * Silero VAD scores every 32 ms of the audio. A stretch of speech becomes one line: it ends at a
 * pause, or after six seconds at the quietest moment of its last three seconds, so that narration
 * without real pauses is still cut into lines. SenseVoice then transcribes each line.
 */
class SpeechLyricsGenerator(
    private val context: Context,
    private val speechModel: SpeechModel,
) {

    sealed interface Event {
        object LoadingModel : Event
        /** [remainingMs] is null until a whole second of audio has been processed. */
        data class Running(val processedMs: Long, val totalMs: Long, val remainingMs: Long?) :
            Event

        /** [lrc] is empty when no speech was found. */
        data class Done(val lrc: String) : Event
    }

    fun generate(song: Song): Flow<Event> = flow {
        emit(Event.LoadingModel)
        val recognizer = OfflineRecognizer(null, recognizerConfig())
        try {
            val vad = Vad(
                context.assets,
                VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = VAD_MODEL)),
            )
            try {
                val lines = ArrayList<String>()
                val segmenter = Segmenter(vad)
                val totalMs = song.duration
                val startedAt = SystemClock.elapsedRealtime()
                var reportedMs = -PROGRESS_STEP_MS

                suspend fun handle(segments: List<Segment>) {
                    for ((samples, startMs) in segments) {
                        val text = transcribe(recognizer, samples)
                        if (text.isNotEmpty()) lines.add(lrcLine(startMs, text))
                    }
                }

                suspend fun report() {
                    val processedMs = min(segmenter.processedMs(), totalMs)
                    if (processedMs - reportedMs < PROGRESS_STEP_MS) return
                    reportedMs = processedMs
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    val remainingMs = if (processedMs < 1000 || elapsed == 0L) null
                    else (totalMs - processedMs) * elapsed / processedMs
                    emit(Event.Running(processedMs, totalMs, remainingMs))
                }

                decode(song.uri) { samples ->
                    handle(segmenter.accept(samples))
                    report()
                }
                handle(segmenter.finish())
                emit(Event.Done(lines.joinToString("\n")))
            } finally {
                vad.release()
            }
        } finally {
            recognizer.release()
        }
    }.flowOn(Dispatchers.Default)

    private fun transcribe(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /** The recognizer reads the model from its files, so it must not be built before they are there. */
    private fun recognizerConfig() = OfflineRecognizerConfig(
        featConfig = FeatureConfig(),
        modelConfig = OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(model = speechModel.modelFile.absolutePath),
            tokens = speechModel.tokensFile.absolutePath,
            numThreads = min(4, Runtime.getRuntime().availableProcessors()),
        ),
    )

    /** Decodes [uri] into 16 kHz mono samples and hands them to [onSamples] in order. */
    private suspend fun decode(uri: Uri, onSamples: suspend (FloatArray) -> Unit) {
        val extractor = MediaExtractor()
        lateinit var format: MediaFormat
        val codec = try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("The song has no audio track")
            format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var converter: To16kMono? = null
            var idleUs = 0L
            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        converter = To16kMono(codec.outputFormat)
                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        if (info.size > 0 && buffer != null &&
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val pcm = (converter ?: To16kMono(codec.outputFormat).also {
                                converter = it
                            }).process(buffer)
                            if (pcm.isNotEmpty()) onSamples(pcm)
                        }
                        codec.releaseOutputBuffer(index, false)
                        idleUs = 0L
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    inputDone -> {
                        // The input is in and the decoder has nothing left to say.
                        idleUs += TIMEOUT_US
                        if (idleUs > STALL_US) throw IOException("The audio decoder stalled")
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
    }

    private fun lrcLine(startMs: Long, text: String) = String.format(
        Locale.ROOT, "[%02d:%02d.%02d]%s",
        startMs / 60000, startMs / 1000 % 60, startMs % 1000 / 10, text,
    )

    private companion object {
        const val PROGRESS_STEP_MS = 250L
        private const val TIMEOUT_US = 10000L
        private const val STALL_US = 5_000_000L
        private const val VAD_MODEL = "sherpa/silero_vad.onnx"
    }
}

private data class Segment(val samples: FloatArray, val startMs: Long)

/**
 * Cuts a 16 kHz stream into lines of speech, each at most [MAX_WINDOWS] windows long.
 *
 * Silero v5 is fed 32 ms at a time ([SHIFT] new samples preceded by [OVERLAP] samples of context)
 * and answers with a speech probability for each window.
 */
private class Segmenter(private val vad: Vad) {
    private val window = FloatArray(SHIFT + OVERLAP)
    private var filled = 0
    private var streamSamples = 0L
    private var segmentSamples = 0L
    private val audio = FloatArray((MAX_WINDOWS + 1) * SHIFT)
    private val probabilities = FloatArray(MAX_WINDOWS + 1)
    private var windows = 0
    private var quiet = 0

    fun processedMs() = streamSamples * 1000 / SAMPLE_RATE

    /** Returns the lines that end inside [samples]. */
    fun accept(samples: FloatArray): List<Segment> {
        val finished = ArrayList<Segment>(1)
        var offset = 0
        while (offset < samples.size) {
            val count = min(window.size - filled, samples.size - offset)
            System.arraycopy(samples, offset, window, filled, count)
            filled += count
            offset += count
            if (filled == window.size) {
                step(finished)
                System.arraycopy(window, SHIFT, window, 0, OVERLAP)
                filled = OVERLAP
            }
        }
        return finished
    }

    /** Returns the line still open at the end of the audio, if it is long enough to keep. */
    fun finish(): List<Segment> =
        if (windows < MIN_SPEECH_WINDOWS) emptyList()
        else listOf(Segment(audio.copyOfRange(0, windows * SHIFT), segmentSamples * 1000 / SAMPLE_RATE))

    private fun step(finished: MutableList<Segment>) {
        val probability = vad.compute(window)
        if (windows == 0) {
            if (probability >= THRESHOLD) {
                segmentSamples = streamSamples
                probabilities[0] = probability
                appendWindow()
            }
        } else {
            val index = windows
            probabilities[index] = probability
            quiet = if (probability >= THRESHOLD) 0 else quiet + 1
            var end = -1
            if (quiet >= MIN_QUIET_WINDOWS) {
                end = index - MIN_QUIET_WINDOWS / 2
            } else if (index + 1 >= MAX_WINDOWS) {
                // No pause in sight: cut at the quietest window of the last three seconds.
                var cut = max(1, index + 1 - LOOK_BACK_WINDOWS)
                for (k in cut + 1..index) if (probabilities[k] < probabilities[cut]) cut = k
                end = if (index + 1 - cut < MIN_TAIL_WINDOWS) index + 1 else cut
            }
            when {
                end == -1 -> appendWindow()
                end == index + 1 -> {
                    appendWindow()
                    finishSegment(end, finished)
                }
                // A pause ends the line in the middle of itself; what follows is not speech.
                quiet >= MIN_QUIET_WINDOWS -> finishSegment(end, finished)
                // A cut inside speech: the next line starts right where this one stopped.
                else -> {
                    val kept = windows - end
                    finishSegment(end, finished)
                    System.arraycopy(audio, end * SHIFT, audio, 0, kept * SHIFT)
                    System.arraycopy(probabilities, end, probabilities, 0, kept)
                    segmentSamples += end * SHIFT
                    windows = kept
                    appendWindow()
                }
            }
        }
        streamSamples += SHIFT
    }

    private fun appendWindow() {
        System.arraycopy(window, 0, audio, windows * SHIFT, SHIFT)
        windows++
    }

    /** Stores the first [end] windows as a finished line, unless it is too short to be speech. */
    private fun finishSegment(end: Int, finished: MutableList<Segment>) {
        if (end >= MIN_SPEECH_WINDOWS) {
            finished.add(Segment(audio.copyOfRange(0, end * SHIFT), segmentSamples * 1000 / SAMPLE_RATE))
        }
        windows = 0
        quiet = 0
    }

    private companion object {
        private const val SHIFT = 512
        private const val OVERLAP = 64
        private const val THRESHOLD = 0.5f
        private const val MIN_QUIET_WINDOWS = 7
        private const val MIN_SPEECH_WINDOWS = 6
        private const val MIN_TAIL_WINDOWS = 15
        private const val MAX_WINDOWS = SAMPLE_RATE * 6 / SHIFT
        private const val LOOK_BACK_WINDOWS = SAMPLE_RATE * 3 / SHIFT
    }
}

/** Turns decoded PCM of any sample rate, channel count and encoding into 16 kHz mono floats. */
private class To16kMono(
    private val sampleRate: Int,
    private val channels: Int,
    private val encoding: Int,
) {
    constructor(format: MediaFormat) : this(
        format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
        // Decoders that do not name their encoding hand out 16-bit samples.
        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        },
    )

    init {
        // Anything else would be read as 16-bit below and turn into noise.
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
            throw IOException("Unsupported PCM encoding $encoding")
        }
    }

    private val floatPcm = encoding == AudioFormat.ENCODING_PCM_FLOAT
    private val frameBytes = channels * if (floatPcm) 4 else 2
    private val step = sampleRate / SAMPLE_RATE.toFloat()
    private val half = step / 2
    private var position = 0f
    private var leftover = FloatArray(0)
    private var leftoverCount = 0

    fun process(buffer: ByteBuffer): FloatArray {
        val input = FloatArray(leftoverCount + buffer.remaining() / frameBytes)
        System.arraycopy(leftover, 0, input, 0, leftoverCount)
        var i = leftoverCount
        buffer.order(ByteOrder.nativeOrder())
        if (floatPcm) {
            val floats = buffer.asFloatBuffer()
            while (floats.remaining() >= channels) {
                var sum = 0f
                repeat(channels) { sum += floats.get() }
                input[i++] = sum / channels
            }
        } else {
            val shorts = buffer.asShortBuffer()
            while (shorts.remaining() >= channels) {
                var sum = 0f
                repeat(channels) { sum += shorts.get() }
                input[i++] = sum / channels / Short.MAX_VALUE
            }
        }
        val last = input.size - 1
        var out = FloatArray(max(0, ((last - half - position) / step).toInt() + 2))
        var count = 0
        // The average over the window doubles as the low-pass filter a resampler needs.
        while (position + half <= last) {
            val low = max(0, (position - half).toInt())
            val high = (position + half).toInt()
            var sum = 0f
            for (k in low..high) sum += input[k]
            out[count++] = sum / (high - low + 1)
            position += step
        }
        val keepFrom = max(0, (position - half).toInt())
        leftoverCount = input.size - keepFrom
        if (leftover.size < leftoverCount) leftover = FloatArray(leftoverCount)
        System.arraycopy(input, keepFrom, leftover, 0, leftoverCount)
        position -= keepFrom
        return if (count == out.size) out else out.copyOf(count)
    }
}
