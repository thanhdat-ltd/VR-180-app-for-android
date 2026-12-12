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
    private lateinit var stereoButton: Button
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
            renderer.menu.timeLabel = timeText.text.toString()
            updateScreenCenter()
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
                renderer.menu.playing = isPlaying
            }
        })

        val metrics = resources.displayMetrics
        renderer = VrRenderer(
            pixelsPerMm = (metrics.xdpi + metrics.ydpi) / 2 / 25.4f,
            onSurfaceReady = { surface ->
                runOnUiThread {
                    player.setVideoSurface(surface)
                    videoSurface?.release()
                    videoSurface = surface
                }
            },
            onGazeAction = { action -> runOnUiThread { perform(action) } },
        )
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            setOnClickListener { toggleControls() }
        }

        renderer.lensSettings = loadLens()
        renderer.menu.flat = renderer.lensSettings.flat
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
        playButton = button("Phát") { togglePlay() }
        stereoButton = button("2 mắt") { setStereo(!renderer.stereo) }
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
    private fun buildLensRow() = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
        val adjustments = listOf(
            GazeAction.CURVE_LESS, GazeAction.CURVE_MORE, GazeAction.CLOSER, GazeAction.APART,
            GazeAction.SMALLER, GazeAction.BIGGER, GazeAction.RESET,
        )
        for (action in adjustments) addView(button(action.label) { perform(action) })
    }

    /** What the buttons do, whether tapped on the screen or looked at through the viewer. */
    private fun perform(action: GazeAction) {
        when (action) {
            GazeAction.BACK -> skip(-SKIP_MS)
            GazeAction.PLAY -> togglePlay()
            GazeAction.FORWARD -> skip(SKIP_MS)
            GazeAction.CENTER -> renderer.recenter()
            GazeAction.CURVE_LESS -> changeLens { it.copy(distortion = (it.distortion - 0.1f).coerceAtLeast(0f)) }
            GazeAction.CURVE_MORE -> changeLens { it.copy(distortion = (it.distortion + 0.1f).coerceAtMost(2f)) }
            GazeAction.CLOSER -> changeLens { it.copy(spacing = (it.spacing - 0.02f).coerceAtLeast(0.7f)) }
            GazeAction.APART -> changeLens { it.copy(spacing = (it.spacing + 0.02f).coerceAtMost(1.3f)) }
            GazeAction.SMALLER -> changeLens { it.copy(zoom = (it.zoom - 0.05f).coerceAtLeast(0.6f)) }
            GazeAction.BIGGER -> changeLens { it.copy(zoom = (it.zoom + 0.05f).coerceAtMost(1.6f)) }
            GazeAction.RESET -> changeLens { LensSettings() }
            GazeAction.MENU -> Unit
            GazeAction.DEPTH_LESS -> changeLens { it.copy(depth = (it.depth + 1f).coerceAtMost(10f)) }
            GazeAction.DEPTH_MORE -> changeLens { it.copy(depth = (it.depth - 1f).coerceAtLeast(-6f)) }
            GazeAction.FLAT -> changeLens { it.copy(flat = !it.flat) }
            GazeAction.EXIT -> {
                setStereo(false)
                controls.visibility = View.VISIBLE
            }
        }
    }

    private fun togglePlay() {
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    private fun skip(millis: Long) {
        val end = player.duration
        if (end > 0) player.seekTo((player.currentPosition + millis).coerceIn(0, end))
    }

    private fun setStereo(on: Boolean) {
        renderer.stereo = on
        stereoButton.text = if (on) "1 mắt" else "2 mắt"
        lensRow.visibility = if (on) View.VISIBLE else View.GONE
        if (on) controls.visibility = View.GONE
    }

    /** The camera cutout can keep the video view off one end of the screen. */
    private fun updateScreenCenter() {
        val position = IntArray(2)
        glView.getLocationOnScreen(position)
        renderer.screenCenterX = windowManager.maximumWindowMetrics.bounds.width() / 2f - position[0]
    }

    private fun changeLens(update: (LensSettings) -> LensSettings) {
        val lens = update(renderer.lensSettings)
        renderer.lensSettings = lens
        getPreferences(MODE_PRIVATE).edit()
            .putFloat("lens_distortion", lens.distortion)
            .putFloat("lens_spacing", lens.spacing)
            .putFloat("lens_zoom", lens.zoom)
            .putFloat("lens_depth", lens.depth)
            .putBoolean("lens_flat", lens.flat)
            .apply()
        renderer.menu.flat = lens.flat
    }

    private fun loadLens(): LensSettings {
        val saved = getPreferences(MODE_PRIVATE)
        return LensSettings(
            distortion = saved.getFloat("lens_distortion", 1f),
            spacing = saved.getFloat("lens_spacing", 1f),
            zoom = saved.getFloat("lens_zoom", 1f),
            depth = saved.getFloat("lens_depth", 0f),
            flat = saved.getBoolean("lens_flat", false),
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
        const val SKIP_MS = 10_000L
    }
}
