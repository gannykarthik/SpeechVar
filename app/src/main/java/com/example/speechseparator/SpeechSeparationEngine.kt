package com.example.speechseparator

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.*
import java.nio.FloatBuffer
import kotlin.math.*

/**
 * Speech Separation Engine — ONNX Runtime + DSP Fallback
 *
 * ## Modes
 *
 * **AI Mode** — When `speech_separator.onnx` is in assets, uses ONNX Runtime
 * for real neural-network-based blind source separation (MossFormer2).
 *
 * **Signal Processing Mode** — When no model is available, uses STFT-based
 * Harmonic-Percussive Source Separation (HPSS) with spectral masking as a demo.
 */
class SpeechSeparationEngine(private val context: Context) {

    companion object {
        private const val TAG = "SpeechSepEngine"
        private const val MODEL_NAME = "speech_separator.onnx"
        private const val SAMPLE_RATE = 16000
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var isModelLoaded = false

    interface SeparationCallback {
        fun onProgress(percent: Int, message: String)
        fun onComplete(speaker1File: File, speaker2File: File)
        fun onError(message: String)
    }

    init {
        loadModel()
    }

    private fun loadModel() {
        try {
            val assetFiles = context.assets.list("") ?: emptyArray()
            if (assetFiles.contains(MODEL_NAME)) {
                Log.d(TAG, "Found $MODEL_NAME in assets, loading...")
                ortEnv = OrtEnvironment.getEnvironment()
                val modelBytes = context.assets.open(MODEL_NAME).use { it.readBytes() }
                ortSession = ortEnv!!.createSession(modelBytes)
                isModelLoaded = true
                Log.d(TAG, "ONNX model loaded successfully!")

                // Log model info
                ortSession?.let { session ->
                    Log.d(TAG, "Input names: ${session.inputNames}")
                    Log.d(TAG, "Output names: ${session.outputNames}")
                    session.inputInfo.forEach { (name, info) ->
                        Log.d(TAG, "  Input '$name': ${info.info}")
                    }
                    session.outputInfo.forEach { (name, info) ->
                        Log.d(TAG, "  Output '$name': ${info.info}")
                    }
                }
            } else {
                Log.d(TAG, "No ONNX model found in assets. Using DSP fallback.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load ONNX model: ${e.message}", e)
            isModelLoaded = false
        }
    }

    fun isModelAvailable(): Boolean = isModelLoaded

    fun separate(audioUri: Uri, callback: SeparationCallback) {
        Thread {
            try {
                callback.onProgress(2, "Reading audio file…")
                val audioData = readAudioData(audioUri)
                if (audioData.isEmpty()) {
                    callback.onError("Could not read audio file")
                    return@Thread
                }

                if (isModelLoaded) {
                    separateWithOnnx(audioData, callback)
                } else {
                    separateWithDSP(audioData, callback)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Separation failed", e)
                callback.onError("Separation failed: ${e.message}")
            }
        }.start()
    }

    // ════════════════════════════════════════════════════════════
    //  ONNX Runtime Model Inference
    // ════════════════════════════════════════════════════════════

    private fun separateWithOnnx(audioData: ShortArray, callback: SeparationCallback) {
        callback.onProgress(10, "Preparing audio for AI model…")

        val env = ortEnv ?: throw IllegalStateException("ONNX env not initialized")
        val session = ortSession ?: throw IllegalStateException("ONNX session not initialized")

        // Convert to float [-1, 1]
        val floatData = FloatArray(audioData.size) {
            audioData[it].toFloat() / Short.MAX_VALUE.toFloat()
        }

        callback.onProgress(20, "Running AI model…")

        // The model expects input shape [1, T] and outputs [1, 2, T]
        val inputName = session.inputNames.first()
        val inputShape = longArrayOf(1, floatData.size.toLong())
        val inputBuffer = FloatBuffer.wrap(floatData)
        val inputTensor = OnnxTensor.createTensor(env, inputBuffer, inputShape)

        callback.onProgress(40, "AI inference in progress…")

        val results = session.run(mapOf(inputName to inputTensor))

        callback.onProgress(70, "Processing AI results…")

        // Get the output tensor
        val outputName = session.outputNames.first()
        val outputTensor = results.get(outputName).get()
        
        // Output shape: [1, 2, T] — batch, num_speakers, time
        val outputData = outputTensor.value

        // Extract speaker signals from the 3D array
        val speaker1Float: FloatArray
        val speaker2Float: FloatArray

        when (outputData) {
            is Array<*> -> {
                // [1, 2, T] as Array<Array<FloatArray>>
                @Suppress("UNCHECKED_CAST")
                val batchOutput = outputData as Array<Array<FloatArray>>
                speaker1Float = batchOutput[0][0]  // batch 0, speaker 0
                speaker2Float = batchOutput[0][1]  // batch 0, speaker 1
            }
            else -> {
                // Fallback: try to get flat float array and split
                Log.w(TAG, "Unexpected output type: ${outputData?.javaClass}, using flat split")
                val flat = (outputTensor as OnnxTensor).floatBuffer
                val totalSize = flat.remaining()
                val half = totalSize / 2
                speaker1Float = FloatArray(half)
                speaker2Float = FloatArray(half)
                flat.get(speaker1Float)
                flat.get(speaker2Float)
            }
        }

        inputTensor.close()
        results.close()

        callback.onProgress(80, "Normalizing outputs…")

        // Normalize both outputs
        normalizeInPlace(speaker1Float)
        normalizeInPlace(speaker2Float)

        // Convert to PCM
        val spk1Samples = floatToPcm(speaker1Float)
        val spk2Samples = floatToPcm(speaker2Float)

        callback.onProgress(90, "Writing output files…")

        val spk1File = File(context.cacheDir, "speaker1_${System.currentTimeMillis()}.wav")
        val spk2File = File(context.cacheDir, "speaker2_${System.currentTimeMillis()}.wav")
        writeWav(spk1File, spk1Samples, SAMPLE_RATE)
        writeWav(spk2File, spk2Samples, SAMPLE_RATE)

        callback.onProgress(100, "AI separation complete!")
        Thread.sleep(150)
        callback.onComplete(spk1File, spk2File)
    }

    // ════════════════════════════════════════════════════════════
    //  Signal-Processing Fallback (HPSS + Spectral Clustering)
    // ════════════════════════════════════════════════════════════

    private fun separateWithDSP(rawSamples: ShortArray, callback: SeparationCallback) {
        // ── 1. Normalize to float [-1, 1] ──
        callback.onProgress(5, "Normalizing audio…")
        val signal = FloatArray(rawSamples.size) {
            rawSamples[it].toFloat() / Short.MAX_VALUE.toFloat()
        }

        // ── 2. STFT ──
        val fftSize = 1024
        val hopSize = 256
        callback.onProgress(10, "Computing spectrogram (STFT)…")

        val padded = if (signal.size < fftSize) {
            FloatArray(fftSize).also { System.arraycopy(signal, 0, it, 0, signal.size) }
        } else signal

        val (magnitudes, phases, numFrames) = DSP.stft(padded, fftSize, hopSize)
        if (numFrames < 3) {
            callback.onError("Audio too short for separation (need at least 0.2s)")
            return
        }

        // ── 3. HPSS ──
        callback.onProgress(20, "Harmonic-percussive decomposition…")
        val timeKernel = minOf(31, numFrames or 1)
        val freqKernel = 31

        val powerSpec = Array(numFrames) { f ->
            FloatArray(magnitudes[f].size) { b -> magnitudes[f][b].pow(2) }
        }

        callback.onProgress(30, "Median filtering (harmonic)…")
        val harmonicEst = DSP.medianFilterTime(powerSpec, timeKernel)

        callback.onProgress(45, "Median filtering (percussive)…")
        val percussiveEst = DSP.medianFilterFreq(powerSpec, freqKernel)

        // ── 4. Wiener soft masks ──
        callback.onProgress(55, "Computing spectral masks…")
        val (harmonicMask, percussiveMask) = DSP.wienerMask(harmonicEst, percussiveEst, power = 2f)

        // ── 5. Split harmonic part into two sources by spectral centroid ──
        callback.onProgress(60, "Clustering spectral energy…")
        val freqBins = magnitudes[0].size
        val harmonicMag = DSP.applyMask(magnitudes, harmonicMask)

        val centroids = FloatArray(numFrames) { f ->
            var numSum = 0f; var denSum = 0f
            for (b in 0 until freqBins) {
                val freq = b.toFloat() * SAMPLE_RATE / fftSize
                numSum += freq * harmonicMag[f][b]
                denSum += harmonicMag[f][b]
            }
            if (denSum > 1e-10f) numSum / denSum else 0f
        }

        val frameEnergy = FloatArray(numFrames) { f ->
            var e = 0f
            for (b in 0 until freqBins) e += harmonicMag[f][b].pow(2)
            e
        }

        val energyThreshold = frameEnergy.max() * 0.01f
        val activeCentroids = centroids.indices
            .filter { frameEnergy[it] > energyThreshold }
            .map { centroids[it] }
            .sorted()

        val splitFreq = if (activeCentroids.isNotEmpty()) {
            activeCentroids[activeCentroids.size / 2]
        } else 1000f

        callback.onProgress(70, "Building source masks…")

        val source1Mag = Array(numFrames) { FloatArray(freqBins) }
        val source2Mag = Array(numFrames) { FloatArray(freqBins) }

        for (f in 0 until numFrames) {
            val centroidDist = centroids[f] - splitFreq
            val sigma = 200f
            val source1Weight = 1f / (1f + exp(centroidDist / sigma))
            val source2Weight = 1f - source1Weight

            for (b in 0 until freqBins) {
                val freq = b.toFloat() * SAMPLE_RATE / fftSize
                val freqFactor1 = 1f / (1f + exp((freq - splitFreq) / (sigma * 0.5f)))
                val freqFactor2 = 1f - freqFactor1
                val w1 = (source1Weight * 0.6f + freqFactor1 * 0.4f).coerceIn(0f, 1f)
                val w2 = (source2Weight * 0.6f + freqFactor2 * 0.4f).coerceIn(0f, 1f)
                source1Mag[f][b] = harmonicMag[f][b] * w1
                source2Mag[f][b] = harmonicMag[f][b] * w2
            }
        }

        val percussiveMag = DSP.applyMask(magnitudes, percussiveMask)
        for (f in 0 until numFrames) {
            for (b in 0 until freqBins) {
                val s1 = source1Mag[f][b]; val s2 = source2Mag[f][b]
                val total = s1 + s2 + 1e-10f
                source1Mag[f][b] += percussiveMag[f][b] * (s1 / total)
                source2Mag[f][b] += percussiveMag[f][b] * (s2 / total)
            }
        }

        // ── 6. ISTFT → time domain ──
        callback.onProgress(80, "Reconstructing Source 1…")
        val source1Signal = DSP.istft(source1Mag, phases, fftSize, hopSize, signal.size)

        callback.onProgress(88, "Reconstructing Source 2…")
        val source2Signal = DSP.istft(source2Mag, phases, fftSize, hopSize, signal.size)

        normalizeInPlace(source1Signal)
        normalizeInPlace(source2Signal)

        callback.onProgress(93, "Writing output files…")
        val spk1Samples = floatToPcm(source1Signal)
        val spk2Samples = floatToPcm(source2Signal)

        val spk1File = File(context.cacheDir, "speaker1_${System.currentTimeMillis()}.wav")
        val spk2File = File(context.cacheDir, "speaker2_${System.currentTimeMillis()}.wav")
        writeWav(spk1File, spk1Samples, SAMPLE_RATE)
        writeWav(spk2File, spk2Samples, SAMPLE_RATE)

        callback.onProgress(100, "Separation complete (Demo Mode)!")
        Thread.sleep(150)
        callback.onComplete(spk1File, spk2File)
    }

    // ════════════════════════════════════════════════════════════
    //  Utility functions
    // ════════════════════════════════════════════════════════════

    private fun normalizeInPlace(signal: FloatArray) {
        var peak = 0f
        for (s in signal) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        if (peak > 1e-6f) {
            val scale = 0.95f / peak
            for (i in signal.indices) signal[i] *= scale
        }
    }

    private fun floatToPcm(signal: FloatArray): ShortArray {
        return ShortArray(signal.size) { i ->
            (signal[i] * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun readAudioData(uri: Uri): ShortArray {
        try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return ShortArray(0)
            val bytes = inputStream.readBytes()
            inputStream.close()

            if (bytes.size < 44) return ShortArray(0)

            // Check for WAV header
            val headerSize = if (bytes.size > 44 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte()
            ) 44 else 0

            val pcmData = bytes.copyOfRange(headerSize, bytes.size)
            val samples = ShortArray(pcmData.size / 2)
            for (i in samples.indices) {
                val idx = i * 2
                if (idx + 1 < pcmData.size) {
                    samples[i] = ((pcmData[idx + 1].toInt() shl 8) or
                            (pcmData[idx].toInt() and 0xFF)).toShort()
                }
            }
            return samples
        } catch (e: Exception) {
            Log.e(TAG, "Error reading audio data", e)
            return ShortArray(0)
        }
    }

    private fun writeWav(file: File, samples: ShortArray, sampleRate: Int) {
        val dataLen = samples.size * 2
        val totalLen = dataLen + 36

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalLen)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1)    // PCM format
        writeShortLE(header, 22, 1)    // Mono
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, sampleRate * 2) // byte rate
        writeShortLE(header, 32, 2)    // block align
        writeShortLE(header, 34, 16)   // bits per sample
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, dataLen)

        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.write(header)
            for (sample in samples) {
                out.write(sample.toInt() and 0xFF)
                out.write((sample.toInt() shr 8) and 0xFF)
            }
        }
    }

    private fun writeIntLE(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
        data[offset + 2] = ((value shr 16) and 0xFF).toByte()
        data[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    fun release() {
        try {
            ortSession?.close()
            ortEnv?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing ONNX resources", e)
        }
        ortSession = null
        ortEnv = null
    }
}
