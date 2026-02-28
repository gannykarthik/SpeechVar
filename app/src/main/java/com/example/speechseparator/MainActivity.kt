package com.example.speechseparator

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    // UI Elements
    private lateinit var tvStatus: TextView
    private lateinit var statusDot: View
    private lateinit var statusContainer: LinearLayout
    private lateinit var tvFileName: TextView
    private lateinit var tvDuration: TextView
    private lateinit var waveformOriginal: WaveformView
    private lateinit var originalPlaybackControls: LinearLayout
    private lateinit var btnPlayOriginal: ImageButton
    private lateinit var seekBarOriginal: SeekBar
    private lateinit var tvOriginalTime: TextView
    private lateinit var btnPickAudio: Button
    private lateinit var btnRecord: Button
    private lateinit var btnSeparate: Button
    private lateinit var processingContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var tvProgress: TextView
    private lateinit var resultsContainer: LinearLayout
    private lateinit var waveformSpeaker1: WaveformView
    private lateinit var waveformSpeaker2: WaveformView
    private lateinit var btnPlaySpeaker1: ImageButton
    private lateinit var btnPlaySpeaker2: ImageButton
    private lateinit var seekBarSpeaker1: SeekBar
    private lateinit var seekBarSpeaker2: SeekBar
    private lateinit var tvSpeaker1Time: TextView
    private lateinit var tvSpeaker2Time: TextView
    private lateinit var btnExportSpeaker1: Button
    private lateinit var btnExportSpeaker2: Button
    private lateinit var tvModelInfo: TextView

    // Engine
    private lateinit var audioEngine: AudioEngine
    private lateinit var separationEngine: SpeechSeparationEngine

    // State
    private var selectedAudioUri: Uri? = null
    private var speaker1File: File? = null
    private var speaker2File: File? = null
    private var isRecording = false
    private val handler = Handler(Looper.getMainLooper())

    // MediaPlayers for separated sources
    private var playerOriginal: MediaPlayer? = null
    private var playerSpeaker1: MediaPlayer? = null
    private var playerSpeaker2: MediaPlayer? = null

    // Permission request codes
    private val PERMISSION_RECORD = 100

    // File picker launcher
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { handleAudioSelected(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        initEngines()
        setupListeners()
        updateModelStatus()
    }

    private fun initViews() {
        tvStatus = findViewById(R.id.tvStatus)
        statusDot = findViewById(R.id.statusDot)
        statusContainer = findViewById(R.id.statusContainer)
        tvFileName = findViewById(R.id.tvFileName)
        tvDuration = findViewById(R.id.tvDuration)
        waveformOriginal = findViewById(R.id.waveformOriginal)
        originalPlaybackControls = findViewById(R.id.originalPlaybackControls)
        btnPlayOriginal = findViewById(R.id.btnPlayOriginal)
        seekBarOriginal = findViewById(R.id.seekBarOriginal)
        tvOriginalTime = findViewById(R.id.tvOriginalTime)
        btnPickAudio = findViewById(R.id.btnPickAudio)
        btnRecord = findViewById(R.id.btnRecord)
        btnSeparate = findViewById(R.id.btnSeparate)
        processingContainer = findViewById(R.id.processingContainer)
        progressBar = findViewById(R.id.progressBar)
        tvProgress = findViewById(R.id.tvProgress)
        resultsContainer = findViewById(R.id.resultsContainer)
        waveformSpeaker1 = findViewById(R.id.waveformSpeaker1)
        waveformSpeaker2 = findViewById(R.id.waveformSpeaker2)
        btnPlaySpeaker1 = findViewById(R.id.btnPlaySpeaker1)
        btnPlaySpeaker2 = findViewById(R.id.btnPlaySpeaker2)
        seekBarSpeaker1 = findViewById(R.id.seekBarSpeaker1)
        seekBarSpeaker2 = findViewById(R.id.seekBarSpeaker2)
        tvSpeaker1Time = findViewById(R.id.tvSpeaker1Time)
        tvSpeaker2Time = findViewById(R.id.tvSpeaker2Time)
        btnExportSpeaker1 = findViewById(R.id.btnExportSpeaker1)
        btnExportSpeaker2 = findViewById(R.id.btnExportSpeaker2)
        tvModelInfo = findViewById(R.id.tvModelInfo)

        // Set waveform colors
        waveformSpeaker1.setColors(
            Color.parseColor("#6C63FF"),
            Color.parseColor("#9D97FF")
        )
        waveformSpeaker2.setColors(
            Color.parseColor("#00D2FF"),
            Color.parseColor("#00E676")
        )
    }

    private fun initEngines() {
        audioEngine = AudioEngine(this)
        separationEngine = SpeechSeparationEngine(this)
    }

    private fun setupListeners() {
        btnPickAudio.setOnClickListener {
            filePickerLauncher.launch("audio/*")
        }

        btnRecord.setOnClickListener {
            if (isRecording) {
                stopRecording()
            } else {
                requestRecordPermission()
            }
        }

        btnSeparate.setOnClickListener {
            selectedAudioUri?.let { uri ->
                startSeparation(uri)
            }
        }

        btnPlayOriginal.setOnClickListener {
            togglePlayback(playerOriginal, selectedAudioUri, btnPlayOriginal, seekBarOriginal, tvOriginalTime, "original")
        }

        btnPlaySpeaker1.setOnClickListener {
            speaker1File?.let {
                togglePlayback(playerSpeaker1, Uri.fromFile(it), btnPlaySpeaker1, seekBarSpeaker1, tvSpeaker1Time, "speaker1")
            }
        }

        btnPlaySpeaker2.setOnClickListener {
            speaker2File?.let {
                togglePlayback(playerSpeaker2, Uri.fromFile(it), btnPlaySpeaker2, seekBarSpeaker2, tvSpeaker2Time, "speaker2")
            }
        }

        btnExportSpeaker1.setOnClickListener {
            speaker1File?.let { exportAudio(it, "Speaker1_Separated") }
        }

        btnExportSpeaker2.setOnClickListener {
            speaker2File?.let { exportAudio(it, "Speaker2_Separated") }
        }

        // SeekBar listeners
        setupSeekBar(seekBarOriginal, "original")
        setupSeekBar(seekBarSpeaker1, "speaker1")
        setupSeekBar(seekBarSpeaker2, "speaker2")
    }

    private fun setupSeekBar(seekBar: SeekBar, tag: String) {
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val player = when (tag) {
                        "original" -> playerOriginal
                        "speaker1" -> playerSpeaker1
                        "speaker2" -> playerSpeaker2
                        else -> null
                    }
                    player?.seekTo(progress)

                    // Update waveform progress
                    val waveform = when (tag) {
                        "original" -> waveformOriginal
                        "speaker1" -> waveformSpeaker1
                        "speaker2" -> waveformSpeaker2
                        else -> null
                    }
                    val duration = player?.duration ?: 1
                    waveform?.setProgress(progress.toFloat() / duration.toFloat())
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun updateModelStatus() {
        if (separationEngine.isModelAvailable()) {
            tvModelInfo.text = "MossFormer Model • AI Mode"
        } else {
            tvModelInfo.text = "MossFormer Model • Demo Mode (place speech_separator.tflite in assets)"
        }
    }

    // ────────────────────────────────────────────────────────────────
    // Audio Selection
    // ────────────────────────────────────────────────────────────────

    private fun handleAudioSelected(uri: Uri) {
        selectedAudioUri = uri
        stopAllPlayback()

        // Get file name
        val fileName = getFileName(uri)
        tvFileName.text = fileName

        // Show waveform and controls
        waveformOriginal.visibility = View.VISIBLE
        originalPlaybackControls.visibility = View.VISIBLE

        // Extract and display waveform
        Thread {
            val waveformData = audioEngine.extractWaveform(uri)
            handler.post {
                waveformOriginal.setWaveformData(waveformData)
                waveformOriginal.setProgress(0f)
            }
        }.start()

        // Get duration
        try {
            val mp = MediaPlayer.create(this, uri)
            val durationMs = mp?.duration ?: 0
            mp?.release()
            tvDuration.text = formatTime(durationMs)
        } catch (_: Exception) {
            tvDuration.text = ""
        }

        // Enable separate button
        btnSeparate.isEnabled = true
        btnSeparate.alpha = 1f

        // Animate button
        val anim = ObjectAnimator.ofFloat(btnSeparate, "translationY", 10f, 0f)
        anim.duration = 300
        anim.interpolator = AccelerateDecelerateInterpolator()
        anim.start()

        // Hide previous results
        resultsContainer.visibility = View.GONE

        setStatus("Audio loaded — Ready to separate", Color.parseColor("#00E676"))
    }

    private fun getFileName(uri: Uri): String {
        var name = "Unknown audio file"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0) {
                        name = cursor.getString(nameIndex)
                    }
                }
            }
        } catch (_: Exception) {}
        return name
    }

    // ────────────────────────────────────────────────────────────────
    // Recording
    // ────────────────────────────────────────────────────────────────

    private fun requestRecordPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                PERMISSION_RECORD
            )
        } else {
            startRecording()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_RECORD && grantResults.isNotEmpty()
            && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            Toast.makeText(this, "Microphone permission required for recording", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startRecording() {
        isRecording = true
        btnRecord.text = "⏹️ Stop"
        statusContainer.setBackgroundResource(R.drawable.bg_status_recording)
        setStatus("Recording...", Color.parseColor("#FF5252"))

        // Pulse animation on status dot
        val pulseAnim = ObjectAnimator.ofFloat(statusDot, "alpha", 1f, 0.3f)
        pulseAnim.duration = 500
        pulseAnim.repeatMode = ValueAnimator.REVERSE
        pulseAnim.repeatCount = ValueAnimator.INFINITE
        pulseAnim.start()

        audioEngine.startRecording(object : AudioEngine.RecordingCallback {
            override fun onAmplitude(amplitude: Float) {
                // Could update a live waveform here
            }

            override fun onRecordingComplete(file: File) {
                handler.post {
                    handleAudioSelected(Uri.fromFile(file))
                }
            }

            override fun onError(message: String) {
                handler.post {
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                    resetRecordingUI()
                }
            }
        })
    }

    private fun stopRecording() {
        audioEngine.stopRecording()
        isRecording = false
        resetRecordingUI()
    }

    private fun resetRecordingUI() {
        btnRecord.text = "🎤 Record"
        statusContainer.setBackgroundResource(R.drawable.bg_status_badge)
        statusDot.clearAnimation()
        statusDot.alpha = 1f
    }

    // ────────────────────────────────────────────────────────────────
    // Separation
    // ────────────────────────────────────────────────────────────────

    private fun startSeparation(uri: Uri) {
        stopAllPlayback()

        // Show processing UI
        processingContainer.visibility = View.VISIBLE
        resultsContainer.visibility = View.GONE
        btnSeparate.isEnabled = false
        btnSeparate.alpha = 0.5f
        btnPickAudio.isEnabled = false
        btnRecord.isEnabled = false

        setStatus("Separating sources...", Color.parseColor("#6C63FF"))

        separationEngine.separate(uri, object : SpeechSeparationEngine.SeparationCallback {
            override fun onProgress(percent: Int, message: String) {
                handler.post {
                    progressBar.progress = percent
                    tvProgress.text = message
                }
            }

            override fun onComplete(speaker1: File, speaker2: File) {
                handler.post {
                    speaker1File = speaker1
                    speaker2File = speaker2
                    showResults()
                }
            }

            override fun onError(message: String) {
                handler.post {
                    processingContainer.visibility = View.GONE
                    btnSeparate.isEnabled = true
                    btnSeparate.alpha = 1f
                    btnPickAudio.isEnabled = true
                    btnRecord.isEnabled = true
                    setStatus("Error: $message", Color.parseColor("#FF5252"))
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }
        })
    }

    private fun showResults() {
        processingContainer.visibility = View.GONE
        resultsContainer.visibility = View.VISIBLE
        btnSeparate.isEnabled = true
        btnSeparate.alpha = 1f
        btnPickAudio.isEnabled = true
        btnRecord.isEnabled = true

        setStatus("Separation complete!", Color.parseColor("#00E676"))
        statusContainer.setBackgroundResource(R.drawable.bg_status_badge)

        // Extract and show waveforms for separated sources
        Thread {
            speaker1File?.let { file ->
                val waveform = audioEngine.extractWaveform(file)
                handler.post {
                    waveformSpeaker1.setWaveformData(waveform)
                }
            }
            speaker2File?.let { file ->
                val waveform = audioEngine.extractWaveform(file)
                handler.post {
                    waveformSpeaker2.setWaveformData(waveform)
                }
            }
        }.start()

        // Animate results appearing
        resultsContainer.alpha = 0f
        resultsContainer.translationY = 30f
        resultsContainer.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(400)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()
    }

    // ────────────────────────────────────────────────────────────────
    // Playback
    // ────────────────────────────────────────────────────────────────

    private fun togglePlayback(
        existingPlayer: MediaPlayer?,
        uri: Uri?,
        button: ImageButton,
        seekBar: SeekBar,
        timeView: TextView,
        tag: String
    ) {
        if (uri == null) return

        val player = when {
            existingPlayer != null && existingPlayer.isPlaying -> {
                existingPlayer.pause()
                button.setImageResource(android.R.drawable.ic_media_play)
                return
            }
            existingPlayer != null -> {
                existingPlayer.start()
                button.setImageResource(android.R.drawable.ic_media_pause)
                startProgressUpdater(existingPlayer, seekBar, timeView, tag)
                return
            }
            else -> {
                val mp = MediaPlayer.create(this, uri)
                mp
            }
        }

        if (player == null) {
            Toast.makeText(this, "Cannot play this audio file", Toast.LENGTH_SHORT).show()
            return
        }

        // Assign to the correct player field
        when (tag) {
            "original" -> playerOriginal = player
            "speaker1" -> playerSpeaker1 = player
            "speaker2" -> playerSpeaker2 = player
        }

        seekBar.max = player.duration
        button.setImageResource(android.R.drawable.ic_media_pause)

        player.setOnCompletionListener {
            button.setImageResource(android.R.drawable.ic_media_play)
            seekBar.progress = 0
            timeView.text = "0:00"

            // Reset waveform progress
            when (tag) {
                "original" -> waveformOriginal.setProgress(0f)
                "speaker1" -> waveformSpeaker1.setProgress(0f)
                "speaker2" -> waveformSpeaker2.setProgress(0f)
            }
        }

        player.start()
        startProgressUpdater(player, seekBar, timeView, tag)
    }

    private fun startProgressUpdater(
        player: MediaPlayer,
        seekBar: SeekBar,
        timeView: TextView,
        tag: String
    ) {
        val updater = object : Runnable {
            override fun run() {
                try {
                    if (player.isPlaying) {
                        val pos = player.currentPosition
                        val dur = player.duration
                        seekBar.progress = pos
                        timeView.text = formatTime(pos)

                        // Update waveform progress
                        val waveform = when (tag) {
                            "original" -> waveformOriginal
                            "speaker1" -> waveformSpeaker1
                            "speaker2" -> waveformSpeaker2
                            else -> null
                        }
                        waveform?.setProgress(pos.toFloat() / dur.toFloat())

                        handler.postDelayed(this, 100)
                    }
                } catch (_: Exception) {}
            }
        }
        handler.post(updater)
    }

    private fun stopAllPlayback() {
        listOf(playerOriginal, playerSpeaker1, playerSpeaker2).forEach { player ->
            try {
                player?.stop()
                player?.release()
            } catch (_: Exception) {}
        }
        playerOriginal = null
        playerSpeaker1 = null
        playerSpeaker2 = null

        btnPlayOriginal.setImageResource(android.R.drawable.ic_media_play)
        btnPlaySpeaker1.setImageResource(android.R.drawable.ic_media_play)
        btnPlaySpeaker2.setImageResource(android.R.drawable.ic_media_play)
    }

    // ────────────────────────────────────────────────────────────────
    // Export
    // ────────────────────────────────────────────────────────────────

    private fun exportAudio(file: File, name: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Use MediaStore for Android 10+
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, "${name}_${System.currentTimeMillis()}.wav")
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/SpeechSeparator")
                }
                val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                uri?.let {
                    contentResolver.openOutputStream(it)?.use { os ->
                        file.inputStream().use { input ->
                            input.copyTo(os)
                        }
                    }
                }
            } else {
                // Legacy storage for older Android
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val exportDir = File(musicDir, "SpeechSeparator")
                exportDir.mkdirs()
                val exportFile = File(exportDir, "${name}_${System.currentTimeMillis()}.wav")
                file.copyTo(exportFile, overwrite = true)
            }
            Toast.makeText(this, "✅ Exported to Music/SpeechSeparator", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ────────────────────────────────────────────────────────────────
    // Utilities
    // ────────────────────────────────────────────────────────────────

    private fun setStatus(text: String, color: Int) {
        tvStatus.text = text
        tvStatus.setTextColor(color)
    }

    private fun formatTime(ms: Int): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%d:%02d", minutes, seconds)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllPlayback()
        audioEngine.release()
        separationEngine.release()
    }
}
