package com.example.speechseparator

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Custom view that renders audio waveform data with smooth gradients and animations.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var amplitudes: FloatArray = FloatArray(0)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var primaryColor = Color.parseColor("#6C63FF")
    private var secondaryColor = Color.parseColor("#00D2FF")
    private var progress: Float = 0f
    private val barWidth = 3f
    private val barGap = 2f
    private val cornerRadius = 2f

    init {
        wavePaint.style = Paint.Style.FILL
        mirrorPaint.style = Paint.Style.FILL
        mirrorPaint.alpha = 80
        centerPaint.color = Color.parseColor("#33FFFFFF")
        centerPaint.strokeWidth = 1f
        progressPaint.style = Paint.Style.FILL
    }

    fun setWaveformData(data: FloatArray) {
        amplitudes = data
        invalidate()
    }

    fun setColors(primary: Int, secondary: Int) {
        primaryColor = primary
        secondaryColor = secondary
        invalidate()
    }

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (amplitudes.isEmpty()) {
            drawPlaceholderWaveform(canvas)
            return
        }
        drawWaveform(canvas)
    }

    private fun drawPlaceholderWaveform(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val centerY = h / 2f

        // Draw center line
        canvas.drawLine(0f, centerY, w, centerY, centerPaint)

        // Draw some placeholder bars
        val numBars = (w / (barWidth + barGap)).toInt()
        val shader = LinearGradient(0f, 0f, w, 0f, primaryColor, secondaryColor, Shader.TileMode.CLAMP)
        wavePaint.shader = shader
        wavePaint.alpha = 40

        for (i in 0 until numBars) {
            val x = i * (barWidth + barGap)
            val amp = (Math.sin(i * 0.3) * 0.3 + 0.1).toFloat()
            val barH = amp * h * 0.4f
            canvas.drawRoundRect(
                x, centerY - barH, x + barWidth, centerY + barH,
                cornerRadius, cornerRadius, wavePaint
            )
        }
        wavePaint.shader = null
        wavePaint.alpha = 255
    }

    private fun drawWaveform(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val centerY = h / 2f

        // Draw center line
        canvas.drawLine(0f, centerY, w, centerY, centerPaint)

        val numBars = (w / (barWidth + barGap)).toInt()
        val samplesPerBar = max(1, amplitudes.size / numBars)

        val progressX = progress * w

        for (i in 0 until min(numBars, amplitudes.size / max(1, samplesPerBar))) {
            val x = i * (barWidth + barGap)

            // Average amplitude for this bar
            var sum = 0f
            val startIdx = i * samplesPerBar
            val endIdx = min(startIdx + samplesPerBar, amplitudes.size)
            for (j in startIdx until endIdx) {
                sum += abs(amplitudes[j])
            }
            val avgAmp = sum / (endIdx - startIdx)

            val barH = max(2f, avgAmp * h * 0.45f)

            val paint = if (x < progressX) {
                wavePaint.apply {
                    shader = LinearGradient(
                        x, centerY - barH, x, centerY + barH,
                        primaryColor, secondaryColor, Shader.TileMode.CLAMP
                    )
                    alpha = 255
                }
            } else {
                wavePaint.apply {
                    shader = null
                    color = Color.parseColor("#33FFFFFF")
                    alpha = 100
                }
            }

            // Upper bar
            canvas.drawRoundRect(
                x, centerY - barH, x + barWidth, centerY - 1f,
                cornerRadius, cornerRadius, paint
            )
            // Lower bar (mirror)
            canvas.drawRoundRect(
                x, centerY + 1f, x + barWidth, centerY + barH,
                cornerRadius, cornerRadius, paint
            )
        }
    }
}
