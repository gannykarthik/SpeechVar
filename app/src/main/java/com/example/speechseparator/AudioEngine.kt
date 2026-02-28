package com.example.speechseparator

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import java.io.*
import kotlin.math.abs

/**
 * Handles audio recording, playback, and waveform extraction.
 */
class AudioEngine(private val context: Context) {

    private var audioRecord: AudioRecord? = null
    private var mediaPlayer: MediaPlayer? = null
    private var isRecording = false
    private var recordedFile: File? = null

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    interface RecordingCallback {
        fun onAmplitude(amplitude: Float)
        fun onRecordingComplete(file: File)
        fun onError(message: String)
    }

    interface PlaybackCallback {
        fun onProgress(currentMs: Int, totalMs: Int)
        fun onComplete()
        fun onError(message: String)
    }

    /**
     * Start recording audio to a temporary file.
     */
    fun startRecording(callback: RecordingCallback) {
        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            recordedFile = File(context.cacheDir, "recorded_audio_${System.currentTimeMillis()}.pcm")
            isRecording = true
            audioRecord?.startRecording()

            Thread {
                val buffer = ShortArray(bufferSize / 2)
                val outputStream = FileOutputStream(recordedFile!!)
                val dataOutputStream = DataOutputStream(BufferedOutputStream(outputStream))

                while (isRecording) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        // Calculate amplitude for waveform
                        var maxAmp = 0
                        for (i in 0 until read) {
                            val amp = abs(buffer[i].toInt())
                            if (amp > maxAmp) maxAmp = amp
                        }
                        val normalizedAmp = maxAmp.toFloat() / Short.MAX_VALUE.toFloat()
                        callback.onAmplitude(normalizedAmp)

                        // Write to file
                        for (i in 0 until read) {
                            dataOutputStream.writeShort(buffer[i].toInt())
                        }
                    }
                }
                dataOutputStream.flush()
                dataOutputStream.close()

                // Convert PCM to WAV
                val wavFile = File(context.cacheDir, "recorded_audio_${System.currentTimeMillis()}.wav")
                pcmToWav(recordedFile!!, wavFile, SAMPLE_RATE, 1, 16)
                recordedFile?.delete()
                recordedFile = wavFile

                callback.onRecordingComplete(wavFile)
            }.start()
        } catch (e: SecurityException) {
            callback.onError("Microphone permission not granted")
        } catch (e: Exception) {
            callback.onError("Recording error: ${e.message}")
        }
    }

    fun stopRecording() {
        isRecording = false
        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null
    }

    /**
     * Play an audio file with progress tracking.
     */
    fun playAudio(uri: Uri, callback: PlaybackCallback) {
        stopPlayback()
        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(context, uri)
                prepare()
                start()
                setOnCompletionListener {
                    callback.onComplete()
                }
            }

            // Progress tracking thread
            Thread {
                val mp = mediaPlayer
                while (mp != null && mp.isPlaying) {
                    try {
                        callback.onProgress(mp.currentPosition, mp.duration)
                        Thread.sleep(100)
                    } catch (_: Exception) {
                        break
                    }
                }
            }.start()
        } catch (e: Exception) {
            callback.onError("Playback error: ${e.message}")
        }
    }

    fun playAudio(file: File, callback: PlaybackCallback) {
        playAudio(Uri.fromFile(file), callback)
    }

    fun stopPlayback() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    fun isPlaying(): Boolean = mediaPlayer?.isPlaying == true

    fun pausePlayback() {
        mediaPlayer?.pause()
    }

    fun resumePlayback() {
        mediaPlayer?.start()
    }

    fun seekTo(position: Int) {
        mediaPlayer?.seekTo(position)
    }

    fun getCurrentPosition(): Int = mediaPlayer?.currentPosition ?: 0
    fun getDuration(): Int = mediaPlayer?.duration ?: 0

    /**
     * Extract waveform amplitudes from an audio file for visualization.
     */
    fun extractWaveform(uri: Uri, numSamples: Int = 200): FloatArray {
        try {
            val mp = MediaPlayer().apply {
                setDataSource(context, uri)
                prepare()
            }
            val duration = mp.duration
            mp.release()

            // Read raw audio data from URI
            val inputStream = context.contentResolver.openInputStream(uri) ?: return FloatArray(0)
            val bytes = inputStream.readBytes()
            inputStream.close()

            if (bytes.size < 44) return FloatArray(0) // Too small for WAV

            // Parse as 16-bit PCM (skip WAV header if present)
            val headerSize = if (bytes.size > 44 && String(bytes, 0, 4) == "RIFF") 44 else 0
            val pcmData = bytes.copyOfRange(headerSize, bytes.size)
            val samples = ShortArray(pcmData.size / 2)
            for (i in samples.indices) {
                val idx = i * 2
                if (idx + 1 < pcmData.size) {
                    samples[i] = ((pcmData[idx + 1].toInt() shl 8) or (pcmData[idx].toInt() and 0xFF)).toShort()
                }
            }

            // Downsample to requested number of bars
            val result = FloatArray(numSamples)
            val samplesPerBin = samples.size / numSamples
            if (samplesPerBin <= 0) return FloatArray(0)

            for (i in 0 until numSamples) {
                var sum = 0f
                val start = i * samplesPerBin
                val end = minOf(start + samplesPerBin, samples.size)
                for (j in start until end) {
                    sum += abs(samples[j].toFloat()) / Short.MAX_VALUE.toFloat()
                }
                result[i] = sum / (end - start)
            }

            return result
        } catch (e: Exception) {
            return FloatArray(0)
        }
    }

    fun extractWaveform(file: File, numSamples: Int = 200): FloatArray {
        return extractWaveform(Uri.fromFile(file), numSamples)
    }

    /**
     * Convert raw PCM file to WAV format.
     */
    private fun pcmToWav(pcmFile: File, wavFile: File, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val pcmData = pcmFile.readBytes()
        val dataLen = pcmData.size
        val totalLen = dataLen + 36

        val header = ByteArray(44)
        // RIFF header
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeInt(header, 4, totalLen)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        // fmt sub-chunk
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeInt(header, 16, 16) // sub-chunk size
        writeShort(header, 20, 1) // PCM
        writeShort(header, 22, channels)
        writeInt(header, 24, sampleRate)
        writeInt(header, 28, sampleRate * channels * bitsPerSample / 8) // byte rate
        writeShort(header, 32, channels * bitsPerSample / 8) // block align
        writeShort(header, 34, bitsPerSample)
        // data sub-chunk
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeInt(header, 40, dataLen)

        FileOutputStream(wavFile).use {
            it.write(header)
            it.write(pcmData)
        }
    }

    private fun writeInt(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
        data[offset + 2] = ((value shr 16) and 0xFF).toByte()
        data[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    fun release() {
        stopRecording()
        stopPlayback()
    }
}
