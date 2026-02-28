package com.example.speechseparator

import kotlin.math.*

/**
 * Digital Signal Processing utilities for audio source separation.
 * Implements FFT, STFT/ISTFT, and spectral masking techniques.
 */
object DSP {

    // ──────────────────────────────────────────────────────────
    // FFT — Cooley-Tukey radix-2 DIT
    // ──────────────────────────────────────────────────────────

    /**
     * In-place Cooley-Tukey FFT.
     * @param re  real parts (length must be power of 2)
     * @param im  imaginary parts
     * @param inverse  true for IFFT
     */
    fun fft(re: FloatArray, im: FloatArray, inverse: Boolean = false) {
        val n = re.size
        require(n == im.size && n > 0 && (n and (n - 1)) == 0) {
            "Length must be a power of 2, got $n"
        }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }

        // Butterfly computation
        var len = 2
        while (len <= n) {
            val halfLen = len / 2
            val angle = (if (inverse) 2.0 else -2.0) * PI / len
            val wRe = cos(angle).toFloat()
            val wIm = sin(angle).toFloat()

            var i = 0
            while (i < n) {
                var curRe = 1f
                var curIm = 0f
                for (k in 0 until halfLen) {
                    val evenIdx = i + k
                    val oddIdx = i + k + halfLen
                    val tRe = curRe * re[oddIdx] - curIm * im[oddIdx]
                    val tIm = curRe * im[oddIdx] + curIm * re[oddIdx]
                    re[oddIdx] = re[evenIdx] - tRe
                    im[oddIdx] = im[evenIdx] - tIm
                    re[evenIdx] = re[evenIdx] + tRe
                    im[evenIdx] = im[evenIdx] + tIm
                    val newCurRe = curRe * wRe - curIm * wIm
                    val newCurIm = curRe * wIm + curIm * wRe
                    curRe = newCurRe
                    curIm = newCurIm
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    // ──────────────────────────────────────────────────────────
    // STFT / ISTFT
    // ──────────────────────────────────────────────────────────

    /**
     * Short-Time Fourier Transform.
     * @return Pair(magnitudes[numFrames][fftSize/2+1], phases[numFrames][fftSize/2+1])
     */
    fun stft(
        signal: FloatArray,
        fftSize: Int = 1024,
        hopSize: Int = 256,
        window: FloatArray = hannWindow(fftSize)
    ): Triple<Array<FloatArray>, Array<FloatArray>, Int> {
        val numFrames = (signal.size - fftSize) / hopSize + 1
        val freqBins = fftSize / 2 + 1
        val magnitudes = Array(numFrames) { FloatArray(freqBins) }
        val phases = Array(numFrames) { FloatArray(freqBins) }

        for (frame in 0 until numFrames) {
            val offset = frame * hopSize
            val re = FloatArray(fftSize)
            val im = FloatArray(fftSize)

            // Apply window
            for (i in 0 until fftSize) {
                val idx = offset + i
                re[i] = if (idx < signal.size) signal[idx] * window[i] else 0f
            }

            fft(re, im)

            for (bin in 0 until freqBins) {
                magnitudes[frame][bin] = sqrt(re[bin] * re[bin] + im[bin] * im[bin])
                phases[frame][bin] = atan2(im[bin], re[bin])
            }
        }

        return Triple(magnitudes, phases, numFrames)
    }

    /**
     * Inverse STFT with overlap-add.
     */
    fun istft(
        magnitudes: Array<FloatArray>,
        phases: Array<FloatArray>,
        fftSize: Int = 1024,
        hopSize: Int = 256,
        outputLength: Int = -1
    ): FloatArray {
        val numFrames = magnitudes.size
        val outLen = if (outputLength > 0) outputLength else (numFrames - 1) * hopSize + fftSize
        val output = FloatArray(outLen)
        val windowSum = FloatArray(outLen)
        val window = hannWindow(fftSize)

        for (frame in 0 until numFrames) {
            val freqBins = magnitudes[frame].size
            val re = FloatArray(fftSize)
            val im = FloatArray(fftSize)

            // Reconstruct complex spectrum
            for (bin in 0 until freqBins) {
                re[bin] = magnitudes[frame][bin] * cos(phases[frame][bin])
                im[bin] = magnitudes[frame][bin] * sin(phases[frame][bin])
            }
            // Mirror for negative frequencies
            for (bin in 1 until fftSize / 2) {
                re[fftSize - bin] = re[bin]
                im[fftSize - bin] = -im[bin]
            }

            fft(re, im, inverse = true)

            // Overlap-add with window
            val offset = frame * hopSize
            for (i in 0 until fftSize) {
                val idx = offset + i
                if (idx < outLen) {
                    output[idx] += re[i] * window[i]
                    windowSum[idx] += window[i] * window[i]
                }
            }
        }

        // Normalize by window sum to avoid amplitude artifacts
        for (i in output.indices) {
            if (windowSum[i] > 1e-8f) {
                output[i] /= windowSum[i]
            }
        }

        return output
    }

    // ──────────────────────────────────────────────────────────
    // Windowing
    // ──────────────────────────────────────────────────────────

    fun hannWindow(size: Int): FloatArray {
        return FloatArray(size) { i ->
            (0.5f * (1f - cos(2f * PI.toFloat() * i / (size - 1))))
        }
    }

    // ──────────────────────────────────────────────────────────
    // Median filtering (for HPSS)
    // ──────────────────────────────────────────────────────────

    /**
     * 1-D median filter on a float array.
     */
    fun medianFilter1D(data: FloatArray, kernelSize: Int): FloatArray {
        val result = FloatArray(data.size)
        val half = kernelSize / 2
        val window = FloatArray(kernelSize)

        for (i in data.indices) {
            var count = 0
            for (k in -half..half) {
                val idx = (i + k).coerceIn(0, data.size - 1)
                window[count++] = data[idx]
            }
            window.sort()
            result[i] = window[kernelSize / 2]
        }
        return result
    }

    /**
     * Apply median filter along time axis (horizontally) of spectrogram.
     * Enhances harmonic (sustained) components.
     */
    fun medianFilterTime(
        spectrogram: Array<FloatArray>,
        kernelSize: Int
    ): Array<FloatArray> {
        val numFrames = spectrogram.size
        val numBins = spectrogram[0].size
        val result = Array(numFrames) { FloatArray(numBins) }

        for (bin in 0 until numBins) {
            // Extract time series for this frequency bin
            val timeSeries = FloatArray(numFrames) { spectrogram[it][bin] }
            val filtered = medianFilter1D(timeSeries, kernelSize)
            for (frame in 0 until numFrames) {
                result[frame][bin] = filtered[frame]
            }
        }
        return result
    }

    /**
     * Apply median filter along frequency axis (vertically) of spectrogram.
     * Enhances percussive (transient) components.
     */
    fun medianFilterFreq(
        spectrogram: Array<FloatArray>,
        kernelSize: Int
    ): Array<FloatArray> {
        val numFrames = spectrogram.size
        val numBins = spectrogram[0].size
        val result = Array(numFrames) { FloatArray(numBins) }

        for (frame in 0 until numFrames) {
            result[frame] = medianFilter1D(spectrogram[frame], kernelSize)
        }
        return result
    }

    // ──────────────────────────────────────────────────────────
    // Wiener-style soft masking
    // ──────────────────────────────────────────────────────────

    /**
     * Create soft masks from two estimate spectrograms using Wiener filtering.
     * mask_i = estimate_i^power / (sum of all estimates^power + eps)
     */
    fun wienerMask(
        estimate1: Array<FloatArray>,
        estimate2: Array<FloatArray>,
        power: Float = 2f,
        eps: Float = 1e-10f
    ): Pair<Array<FloatArray>, Array<FloatArray>> {
        val numFrames = estimate1.size
        val numBins = estimate1[0].size
        val mask1 = Array(numFrames) { FloatArray(numBins) }
        val mask2 = Array(numFrames) { FloatArray(numBins) }

        for (f in 0 until numFrames) {
            for (b in 0 until numBins) {
                val e1 = estimate1[f][b].pow(power)
                val e2 = estimate2[f][b].pow(power)
                val total = e1 + e2 + eps
                mask1[f][b] = (e1 / total).coerceIn(0f, 1f)
                mask2[f][b] = (e2 / total).coerceIn(0f, 1f)
            }
        }

        return Pair(mask1, mask2)
    }

    /**
     * Apply a spectral mask to magnitude spectrogram.
     */
    fun applyMask(
        magnitudes: Array<FloatArray>,
        mask: Array<FloatArray>
    ): Array<FloatArray> {
        val numFrames = magnitudes.size
        val numBins = magnitudes[0].size
        return Array(numFrames) { f ->
            FloatArray(numBins) { b ->
                magnitudes[f][b] * mask[f][b]
            }
        }
    }

    // ──────────────────────────────────────────────────────────
    // Utility: next power of 2
    // ──────────────────────────────────────────────────────────

    fun nextPow2(n: Int): Int {
        var v = n - 1
        v = v or (v shr 1)
        v = v or (v shr 2)
        v = v or (v shr 4)
        v = v or (v shr 8)
        v = v or (v shr 16)
        return v + 1
    }
}
