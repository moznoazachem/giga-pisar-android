package ru.gigapisar.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import ru.gigapisar.audio.AudioChunker
import ru.gigapisar.audio.AudioRecorder
import ru.gigapisar.model.ModelConfig
import ru.gigapisar.model.ModelManager
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

class GigaAmOnnxRecognizer(
    context: Context,
    private val modelManager: ModelManager =
        ModelManager(context),
) {
    // onnxruntime-android ships Microsoft telemetry (1DS); the app must send nothing anywhere.
    private val environment =
        OrtEnvironment.getEnvironment().apply { setTelemetry(false) }

    // GigaAM v3, kept until v4 is downloaded.
    private var session: OrtSession? = null
    private var vocabulary: List<String>? = null

    // GigaAM v4.
    private var encoder: OrtSession? = null
    private var advance: OrtSession? = null
    private var pieces: List<String>? = null
    private var head = 0

    /**
     * Any length: a take longer than the model hears at once is cut at pauses into
     * pieces of up to [CHUNK_SECONDS], recognized one by one and joined.
     */
    @Synchronized
    fun transcribe(pcm: ShortArray): String {
        require(pcm.isNotEmpty()) {
            "Empty audio"
        }
        val new = modelManager.isNewInstalled()
        // v4 writes a word or two over plain noise; a take this quiet holds no speech.
        if (new && loudness(pcm) < SILENCE_DB) return ""
        if (new && session != null) {
            session?.close()
            session = null
            vocabulary = null
        }
        val recognize: (ShortArray) -> String = if (new) ::transcribePieceNew else ::transcribePiece
        val started = android.os.SystemClock.elapsedRealtime()
        val bounds = AudioChunker.bounds(pcm, AudioRecorder.SAMPLE_RATE, CHUNK_SECONDS)
        val text =
            if (bounds.size == 1) {
                recognize(pcm)
            } else {
                bounds
                    .map { range -> recognize(pcm.copyOfRange(range.first, range.last + 1)).trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
            }
        // Timing only, never the words.
        android.util.Log.i(
            "GigaPisar",
            "recognized ${pcm.size * 1000L / AudioRecorder.SAMPLE_RATE} ms of audio in " +
                "${android.os.SystemClock.elapsedRealtime() - started} ms, model ${if (new) "v4" else "v3"}",
        )
        return text
    }

    /**
     * v4: the encoder returns the lengths and the projections of its heads, the second model
     * turns them into tokens [steps, heads, 1]; a step with nothing to say is -1.
     */
    private fun transcribePieceNew(pcm: ShortArray): String {
        if (pcm.size < AudioRecorder.SAMPLE_RATE / 10) return ""
        require(pcm.size <= AudioRecorder.SAMPLE_RATE * 25) { "Audio is longer than 25 seconds" }
        openNew()
        val extracted = FeatureExtractor.extract(pcm)
        val frames = extracted.frameCount.toLong()
        val featureTensor =
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(extracted.features), longArrayOf(1L, FeatureExtractor.N_MELS.toLong(), frames))
        val lengthTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(frames)), longArrayOf(1L))
        try {
            encoder!!.run(mapOf("audio_signal" to featureTensor, "length" to lengthTensor)).use { encoded ->
                check(encoded.size() >= 2) { "The encoder returned ${encoded.size()} outputs instead of two" }
                val inputs = mapOf("projected" to encoded[1] as OnnxTensor, "lengths" to encoded[0] as OnnxTensor)
                advance!!.run(inputs).use { advanced ->
                    val tokens = advanced[0] as OnnxTensor
                    val shape = tokens.info.shape
                    if (shape.size != 3) return ""
                    val steps = shape[0].toInt()
                    val heads = shape[1].toInt()
                    val batch = shape[2].toInt()
                    if (steps == 0) return ""
                    check(head < heads && batch >= 1) { "The model returned tokens of an unexpected shape: ${shape.joinToString()}" }
                    val ids = tokens.longBuffer
                    val vocabulary = pieces!!
                    val text = StringBuilder()
                    for (step in 0 until steps) {
                        val id = ids.get((step * heads + head) * batch).toInt()
                        if (id < 0 || id >= vocabulary.size) continue
                        val piece = vocabulary[id]
                        if (!piece.startsWith("<")) text.append(piece)   // skip <unk> and friends
                    }
                    return text.toString().replace('▁', ' ').trim()
                }
            }
        } finally {
            featureTensor.close()
            lengthTensor.close()
        }
    }

    private fun openNew() {
        if (encoder != null && advance != null && pieces != null) return
        val started = android.os.SystemClock.elapsedRealtime()
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(max(2, Runtime.getRuntime().availableProcessors() - 1))
        try {
            if (encoder == null) encoder = environment.createSession(modelManager.file(ModelConfig.ENCODER_FILE_NAME).absolutePath, options)
            if (advance == null) advance = environment.createSession(modelManager.file(ModelConfig.ADVANCE_FILE_NAME).absolutePath, options)
        } finally {
            options.close()
        }
        pieces = SentencePieces.read(modelManager.file(ModelConfig.TOKENIZER_FILE_NAME))
        // The encoder gives every head; we read the one with punctuation.
        head = SentencePieces.heads(modelManager.file(ModelConfig.CONFIG_FILE_NAME)).indexOf("e2e").coerceAtLeast(0)
        android.util.Log.i("GigaPisar", "model v4 loaded in ${android.os.SystemClock.elapsedRealtime() - started} ms")
    }

    /** The loudest tenth of a second, in dBFS, past the first 0.3 s where the key click sits. */
    private fun loudness(pcm: ShortArray): Float {
        val window = AudioRecorder.SAMPLE_RATE / 10
        val from = minOf(pcm.size, AudioRecorder.SAMPLE_RATE * 3 / 10)
        if (pcm.size - from < window / 2) return 0f
        var peak = 0.0
        var i = from
        while (i < pcm.size) {
            val to = minOf(pcm.size, i + window)
            var sum = 0.0
            for (j in i until to) {
                val v = pcm[j] / 32768.0
                sum += v * v
            }
            peak = max(peak, kotlin.math.sqrt(sum / (to - i)))
            i += window
        }
        return max(-100.0, 20.0 * kotlin.math.log10(peak + 1e-10)).toFloat()
    }

    private fun transcribePiece(pcm: ShortArray): String {
        if (pcm.size < AudioRecorder.SAMPLE_RATE / 10) return ""

        require(
            pcm.size <=
                AudioRecorder.SAMPLE_RATE * 25,
        ) {
            "Audio is longer than 25 seconds"
        }

        val currentSession =
            getSession()

        val currentVocabulary =
            getVocabulary()

        val extracted =
            FeatureExtractor.extract(pcm)

        val features =
            extracted.features

        val frameCount =
            extracted.frameCount

        val featureTensor =
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(features),
                longArrayOf(
                    1L,
                    FeatureExtractor.N_MELS.toLong(),
                    frameCount.toLong(),
                ),
            )

        val lengthTensor =
            OnnxTensor.createTensor(
                environment,
                LongBuffer.wrap(
                    longArrayOf(frameCount.toLong()),
                ),
                longArrayOf(1L),
            )

        try {
            val result =
                currentSession.run(
                    mapOf(
                        "features" to featureTensor,
                        "feature_lengths" to lengthTensor,
                    ),
                )

            result.use { result ->
                @Suppress("UNCHECKED_CAST")
                val output =
                    result[0].value
                        as Array<Array<FloatArray>>

                return decodeCtc(
                    output = output[0],
                    vocabulary = currentVocabulary,
                )
            }
        } finally {
            featureTensor.close()
            lengthTensor.close()
        }
    }

    @Synchronized
    private fun getSession(): OrtSession {
        session?.let { return it }

        check(modelManager.isInstalled()) {
            "GigaAM model is not installed"
        }

        val options =
            OrtSession.SessionOptions()

        options.setIntraOpNumThreads(
            max(
                2,
                Runtime
                    .getRuntime()
                    .availableProcessors() - 1,
            ),
        )

        val created =
            environment.createSession(
                modelManager.legacyModelFile.absolutePath,
                options,
            )

        options.close()

        session = created

        return created
    }

    private fun getVocabulary(): List<String> {
        vocabulary?.let { return it }

        val tokens =
            modelManager.legacyVocabFile
                .readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .sortedBy { line ->
                    line
                        .substringAfterLast(' ')
                        .trim()
                        .toInt()
                }.map { line ->
                    val separator =
                        line.lastIndexOf(' ')

                    val token =
                        line.substring(
                            0,
                            separator,
                        )

                    token
                }

        check(tokens.size == ModelConfig.LEGACY_VOCAB_SIZE) {
            "Unexpected vocabulary size"
        }

        vocabulary = tokens

        return tokens
    }

    private fun decodeCtc(
        output: Array<FloatArray>,
        vocabulary: List<String>,
    ): String {
        val blankId =
            vocabulary.indexOf("<blk>")

        require(blankId >= 0) {
            "В vocabulary отсутствует <blk>"
        }

        val pieces =
            StringBuilder()

        var previousId = -1

        for (time in output.indices) {
            val logits =
                output[time]

            var bestId = 0
            var bestValue =
                Float.NEGATIVE_INFINITY

            for (id in logits.indices) {
                val value =
                    logits[id]

                if (value > bestValue) {
                    bestValue = value
                    bestId = id
                }
            }

            // CTC blank
            if (bestId == blankId) {
                previousId = -1
                continue
            }

            // CTC collapse repeated token
            if (bestId == previousId) {
                continue
            }

            previousId = bestId

            if (bestId >= vocabulary.size) {
                continue
            }

            val token =
                vocabulary[bestId]

            if (token == "<unk>") {
                continue
            }

            pieces.append(
                token.replace(
                    "▁",
                    " ",
                ),
            )
        }

        return pieces
            .toString()
            .replace(
                Regex("\\s+"),
                " ",
            ).trim()
    }

    @Synchronized
    fun close() {
        session?.close()
        session = null
        encoder?.close()
        encoder = null
        advance?.close()
        advance = null
    }

    private object FeatureExtractor {
        const val N_MELS = 64

        private const val SAMPLE_RATE = 16_000
        private const val N_FFT = 320
        private const val WIN_LENGTH = 320
        private const val HOP_LENGTH = 160
        private const val N_FREQS = N_FFT / 2 + 1
        private const val EPSILON = 1e-9f

        private val window =
            FloatArray(WIN_LENGTH) { n ->
                (
                    0.5 -
                        0.5 *
                        cos(
                            2.0 *
                                PI *
                                n /
                                WIN_LENGTH,
                        )
                ).toFloat()
            }

        private val bitReversal64 =
            IntArray(64) { i ->
                var rev = 0
                var temp = i
                for (b in 0 until 6) {
                    rev = (rev shl 1) or (temp and 1)
                    temp = temp shr 1
                }
                rev
            }

        private val cos5 =
            FloatArray(25) { idx ->
                val k1 = idx / 5
                val n1 = idx % 5
                cos(2.0 * PI * n1 * k1 / 5.0).toFloat()
            }

        private val sin5 =
            FloatArray(25) { idx ->
                val k1 = idx / 5
                val n1 = idx % 5
                (-sin(2.0 * PI * n1 * k1 / 5.0)).toFloat()
            }

        private val cosTwiddle =
            FloatArray(5 * 64) { idx ->
                val k1 = idx / 64
                val n2 = idx % 64
                cos(2.0 * PI * n2 * k1 / 320.0).toFloat()
            }

        private val sinTwiddle =
            FloatArray(5 * 64) { idx ->
                val k1 = idx / 64
                val n2 = idx % 64
                (-sin(2.0 * PI * n2 * k1 / 320.0)).toFloat()
            }

        private val cosFft64 =
            FloatArray(32) { j ->
                cos(-2.0 * PI * j / 64.0).toFloat()
            }

        private val sinFft64 =
            FloatArray(32) { j ->
                sin(-2.0 * PI * j / 64.0).toFloat()
            }

        private val melFilters =
            createMelFilters()

        data class Result(
            val features: FloatArray,
            val frameCount: Int,
        ) {
            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (javaClass != other?.javaClass) return false

                other as Result

                if (frameCount != other.frameCount) return false
                if (!features.contentEquals(other.features)) return false

                return true
            }

            override fun hashCode(): Int {
                var result = frameCount
                result = 31 * result + features.contentHashCode()
                return result
            }
        }

        fun extract(pcm: ShortArray): Result {
            require(
                pcm.size >= WIN_LENGTH,
            ) {
                "Audio is too short"
            }

            val frameCount =
                (pcm.size - WIN_LENGTH) /
                    HOP_LENGTH + 1

            val features =
                FloatArray(
                    N_MELS * frameCount,
                )

            val power =
                FloatArray(N_FREQS)

            val x = FloatArray(WIN_LENGTH)
            val re64 = FloatArray(64)
            val im64 = FloatArray(64)

            for (frame in 0 until frameCount) {
                val start =
                    frame * HOP_LENGTH

                for (n in 0 until WIN_LENGTH) {
                    x[n] =
                        (
                            pcm[start + n]
                                .toFloat() /
                                32768.0f
                        ) *
                        window[n]
                }

                for (k1 in 0 until 5) {
                    val k1Offset = k1 * 64
                    val k1FiveOffset = k1 * 5

                    for (n2 in 0 until 64) {
                        var zReal = 0f
                        var zImag = 0f
                        for (n1 in 0 until 5) {
                            val sample = x[n1 * 64 + n2]
                            val idx5 = k1FiveOffset + n1
                            zReal += sample * cos5[idx5]
                            zImag += sample * sin5[idx5]
                        }
                        val twIdx = k1Offset + n2
                        val cTw = cosTwiddle[twIdx]
                        val sTw = sinTwiddle[twIdx]

                        re64[n2] = zReal * cTw - zImag * sTw
                        im64[n2] = zReal * sTw + zImag * cTw
                    }

                    for (i in 0 until 64) {
                        val j = bitReversal64[i]
                        if (i < j) {
                            val tr = re64[i]
                            re64[i] = re64[j]
                            re64[j] = tr

                            val ti = im64[i]
                            im64[i] = im64[j]
                            im64[j] = ti
                        }
                    }

                    var len = 2
                    while (len <= 64) {
                        val half = len shr 1
                        val step = 64 / len
                        for (i in 0 until 64 step len) {
                            for (j in 0 until half) {
                                val tableIdx = j * step
                                val wr = cosFft64[tableIdx]
                                val wi = sinFft64[tableIdx]
                                val idx = i + j + half

                                val tr = wr * re64[idx] - wi * im64[idx]
                                val ti = wr * im64[idx] + wi * re64[idx]

                                re64[idx] = re64[i + j] - tr
                                im64[idx] = im64[i + j] - ti

                                re64[i + j] += tr
                                im64[i + j] += ti
                            }
                        }
                        len = len shl 1
                    }

                    for (k2 in 0..32) {
                        val k = k1 + 5 * k2
                        if (k < N_FREQS) {
                            val rK = re64[k2]
                            val iK = im64[k2]
                            power[k] = rK * rK + iK * iK
                        }
                    }
                }

                for (mel in 0 until N_MELS) {
                    var energy = 0.0

                    val filterStart =
                        mel * N_FREQS

                    for (k in 0 until N_FREQS) {
                        energy +=
                            power[k] *
                            melFilters[
                                filterStart + k,
                            ]
                    }

                    val value =
                        ln(
                            max(
                                energy,
                                EPSILON.toDouble(),
                            ),
                        ).toFloat()

                    features[
                        mel * frameCount +
                            frame,
                    ] = value
                }
            }

            return Result(
                features = features,
                frameCount = frameCount,
            )
        }

        private fun createMelFilters(): FloatArray {
            val filters =
                FloatArray(
                    N_MELS * N_FREQS,
                )

            fun hzToMel(hz: Double): Double =
                2595.0 *
                    kotlin.math.log10(
                        1.0 + hz / 700.0,
                    )

            fun melToHz(mel: Double): Double =
                700.0 *
                    (
                        kotlin.math.exp(
                            (mel / 2595.0) * ln(10.0),
                        ) - 1.0
                    )

            val minMel =
                hzToMel(0.0)

            val maxMel =
                hzToMel(
                    SAMPLE_RATE / 2.0,
                )

            val points =
                DoubleArray(
                    N_MELS + 2,
                )

            for (i in points.indices) {
                points[i] =
                    melToHz(
                        minMel +
                            (
                                maxMel -
                                    minMel
                            ) *
                            i /
                            (N_MELS + 1),
                    )
            }

            val frequencies =
                DoubleArray(N_FREQS) { k ->
                    k.toDouble() *
                        (
                            SAMPLE_RATE / 2.0
                        ) /
                        (N_FREQS - 1)
                }

            for (mel in 0 until N_MELS) {
                val left =
                    points[mel]

                val center =
                    points[mel + 1]

                val right =
                    points[mel + 2]

                for (k in 0 until N_FREQS) {
                    val frequency =
                        frequencies[k]

                    val value =
                        when {
                            frequency < left ->
                                0.0

                            frequency <= center ->
                                (
                                    frequency -
                                        left
                                ) /
                                    (
                                        center -
                                            left
                                    )

                            frequency <= right ->
                                (
                                    right -
                                        frequency
                                ) /
                                    (
                                        right -
                                            center
                                    )

                            else ->
                                0.0
                        }

                    filters[
                        mel * N_FREQS + k,
                    ] =
                        value
                            .coerceIn(0.0, 1.0)
                            .toFloat()
                }
            }

            return filters
        }
    }

    private companion object {
        /** A little under the model's 25 seconds, so a cut at the limit never trips it. */
        const val CHUNK_SECONDS = 24.0

        /** Below this a take is silence for v4, as in the desktop apps. */
        const val SILENCE_DB = -40f
    }
}
