package com.example.vr180player

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer

class MainActivity : Activity(), SensorEventListener {

    private lateinit var player: ExoPlayer
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: VrRenderer
    private lateinit var controls: LinearLayout
    private lateinit var lensRow: LinearLayout
    private lateinit var playButton: Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeText: TextView
    private lateinit var sensorManager: SensorManager

    private val handler = Handler(Looper.getMainLooper())
    private var videoSurface: Surface? = null
    private var seeking = false
    private val rawRotation = FloatArray(16)
    private val screenRotation = FloatArray(16)

    private val progressUpdate = object : Runnable {
        override fun run() {
            val duration = player.duration.coerceAtLeast(0)
            val position = player.currentPosition
            if (!seeking && duration > 0) seekBar.progress = (position * seekBar.max / duration).toInt()
            timeText.text = "${formatTime(position)} / ${formatTime(duration)}"
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        sensorManager = getSystemService(SensorManager::class.java)

        // Try another decoder, including a software one, if the preferred one fails to start.
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers).build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                showError(error)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.text = if (isPlaying) "Tạm dừng" else "Phát"
            }
        })

        val metrics = resources.displayMetrics
        renderer = VrRenderer((metrics.xdpi + metrics.ydpi) / 2 / 25.4f) { surface ->
            runOnUiThread {
                player.setVideoSurface(surface)
                videoSurface?.release()
                videoSurface = surface
            }
        }
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            setOnClickListener { toggleControls() }
        }

        renderer.lensSettings = loadLens()
        controls = buildControls()
        val root = FrameLayout(this)
        root.addView(glView)
        root.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        if (!openFrom(intent)) pickVideo()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent): Boolean {
        val uri = intent.data ?: return false
        play(uri)
        return true
    }

    private fun play(uri: Uri) {
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()
        renderer.recenter()
    }

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
        startActivityForResult(intent, PICK_VIDEO)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == PICK_VIDEO && resultCode == RESULT_OK && uri != null) play(uri)
    }

    private fun buildControls(): LinearLayout {
        playButton = button("Phát") { if (player.isPlaying) player.pause() else player.play() }
        val stereoButton = button("2 mắt") {}
        stereoButton.setOnClickListener {
            renderer.stereo = !renderer.stereo
            stereoButton.text = if (renderer.stereo) "1 mắt" else "2 mắt"
            lensRow.visibility = if (renderer.stereo) View.VISIBLE else View.GONE
            if (renderer.stereo) controls.visibility = View.GONE
        }
        timeText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setPadding(24, 0, 24, 0)
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(bar: SeekBar) {
                    seeking = true
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    seeking = false
                    val duration = player.duration
                    if (duration > 0) player.seekTo(duration * bar.progress / bar.max)
                }
            })
        }

        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(button("Chọn video") { pickVideo() })
            addView(playButton)
            addView(button("Căn giữa") { renderer.recenter() })
            addView(stereoButton)
            addView(timeText)
        }
        lensRow = buildLensRow()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(48, 12, 48, 12)
            addView(lensRow, LinearLayout.LayoutParams(-1, -2))
            addView(seekBar, LinearLayout.LayoutParams(-1, -2))
            addView(buttons, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** Fine tuning for the viewer, shown only in two-eye mode. */
    private fun buildLensRow(): LinearLayout {
        fun change(update: (LensSettings) -> LensSettings) {
            val lens = update(renderer.lensSettings)
            renderer.lensSettings = lens
            getPreferences(MODE_PRIVATE).edit()
                .putFloat("distortion", lens.distortion)
                .putFloat("spacing", lens.spacing)
                .putFloat("zoom", lens.zoom)
                .apply()
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            addView(button("Cong −") { change { it.copy(distortion = (it.distortion - 0.1f).coerceAtLeast(0f)) } })
            addView(button("Cong +") { change { it.copy(distortion = (it.distortion + 0.1f).coerceAtMost(2f)) } })
            addView(button("Hình gần nhau") { change { it.copy(spacing = (it.spacing - 0.02f).coerceAtLeast(0.7f)) } })
            addView(button("Hình xa nhau") { change { it.copy(spacing = (it.spacing + 0.02f).coerceAtMost(1.3f)) } })
            addView(button("Thu nhỏ") { change { it.copy(zoom = (it.zoom - 0.05f).coerceAtLeast(0.6f)) } })
            addView(button("Phóng to") { change { it.copy(zoom = (it.zoom + 0.05f).coerceAtMost(1.6f)) } })
            addView(button("Mặc định") { change { LensSettings() } })
        }
    }

    private fun loadLens(): LensSettings {
        val saved = getPreferences(MODE_PRIVATE)
        return LensSettings(
            distortion = saved.getFloat("distortion", 1f),
            spacing = saved.getFloat("spacing", 1f),
            zoom = saved.getFloat("zoom", 1f),
        )
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun toggleControls() {
        controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        if (sensor == null) {
            toast("Điện thoại không có cảm biến xoay")
        } else {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        handler.post(progressUpdate)
    }

    override fun onPause() {
        player.pause()
        sensorManager.unregisterListener(this)
        handler.removeCallbacks(progressUpdate)
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        player.release()
        videoSurface?.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rawRotation, event.values)
        val flipped = display?.rotation == Surface.ROTATION_270
        SensorManager.remapCoordinateSystem(
            rawRotation,
            if (flipped) SensorManager.AXIS_MINUS_Y else SensorManager.AXIS_Y,
            if (flipped) SensorManager.AXIS_X else SensorManager.AXIS_MINUS_X,
            screenRotation,
        )
        renderer.setHeadRotation(screenRotation)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun showError(error: PlaybackException) {
        Log.e("VR180", "Playback failed", error)
        val format = (error as? ExoPlaybackException)
            ?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }
            ?.rendererFormat
        val details = buildString {
            append(error.errorCodeName)
            if (format != null) {
                append("\n\nĐịnh dạng: ${format.sampleMimeType} ${format.codecs.orEmpty()}")
                append("\nKích thước: ${format.width}x${format.height}, ${format.frameRate} fps")
            }
            append("\n\n${error.cause?.message.orEmpty()}")
        }
        AlertDialog.Builder(this)
            .setTitle("Không phát được video")
            .setMessage(details)
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun formatTime(millis: Long) = DateUtils.formatElapsedTime(millis / 1000)

    private companion object {
        const val PICK_VIDEO = 1
    }
}
