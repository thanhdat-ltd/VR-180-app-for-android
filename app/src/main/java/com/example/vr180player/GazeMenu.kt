package com.example.vr180player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** [repeats]: keeps firing while the gaze stays on the button. */
enum class GazeAction(val label: String, val repeats: Boolean = false) {
    BACK("« 10 giây", true), PLAY("Phát"), FORWARD("10 giây »", true), CENTER("Căn giữa"),
    CURVE_LESS("Cong −", true), CURVE_MORE("Cong +", true), CLOSER("Gần nhau", true), APART("Xa nhau", true),
    SMALLER("Thu nhỏ", true), BIGGER("Phóng to", true), RESET("Mặc định"), EXIT("Thoát 2 mắt"),
    DEPTH_LESS("Đẩy xa", true), DEPTH_MORE("Kéo gần", true), FLAT("Xem 2D"),

    /** The keyboard / X icon under the panel; handled by the menu itself. */
    MENU(""),
}

/**
 * Buttons operated by looking at them. Looking down shows a small keyboard icon; looking at
 * the icon opens a button panel, which stays where it is until the X in the icon's place is used.
 * Used from the GL thread, except for [playing] and [timeLabel].
 */
class GazeMenu {
    @Volatile
    var playing = false

    @Volatile
    var timeLabel = ""

    @Volatile
    var flat = false

    var visible = false
        private set

    private var open = false

    /** 0..1: how far the current button is from being clicked. */
    var progress = 0f
        private set

    /** Column-major 3x3: camera directions to panel directions (x right, y up, -z towards the panel). */
    val cameraToMenu = FloatArray(9)

    val bitmap: Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)

    private var yaw = 0f
    private var hovered: GazeAction? = null
    private var hoverStart = 0L
    private var wait = DWELL_MS
    private var drawn = ""
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    fun hide() {
        visible = false
        open = false
        hovered = null
        progress = 0f
    }

    /** Forces the next [redraw] to report a change, for example after the GL texture is recreated. */
    fun invalidate() {
        drawn = ""
    }

    /**
     * [head] is the row-major camera-to-world rotation (world z is up).
     * Returns the button to click now, if any.
     */
    fun update(head: FloatArray, now: Long): GazeAction? {
        // The camera looks along its -z axis.
        val pitch = asin((-head[10]).coerceIn(-1f, 1f))
        val heading = atan2(-head[2], -head[6])
        if (!open) {
            // Only the icon: it comes into reach when looking down and follows the heading.
            val limit = if (visible) HIDE_ABOVE else SHOW_BELOW
            if (pitch > radians(limit)) {
                hide()
                return null
            }
            visible = true
            // Heading is meaningless when looking almost straight down, so keep the last one.
            if (pitch > radians(-70f)) yaw = heading
        }
        orient(head)

        val target = buttonUnderGaze()
        if (target != hovered) {
            hovered = target
            hoverStart = now
            wait = DWELL_MS
        }
        if (target == null) {
            progress = 0f
            return null
        }
        if (wait == NEVER) {
            progress = 0f
            return null
        }
        progress = ((now - hoverStart).toFloat() / wait).coerceIn(0f, 1f)
        if (progress < 1f) return null
        progress = 0f
        hoverStart = now
        wait = if (target.repeats) REPEAT_MS else NEVER
        if (target != GazeAction.MENU) return target
        // The gaze is still on the icon, and stays disarmed until it moves off and back.
        open = !open
        return null
    }

    private fun orient(head: FloatArray) {
        val tilt = radians(PANEL_PITCH)
        val forward = floatArrayOf(sin(yaw) * cos(tilt), cos(yaw) * cos(tilt), sin(tilt))
        val right = floatArrayOf(cos(yaw), -sin(yaw), 0f)
        val up = floatArrayOf(
            right[1] * forward[2] - right[2] * forward[1],
            right[2] * forward[0] - right[0] * forward[2],
            right[0] * forward[1] - right[1] * forward[0],
        )
        for (column in 0..2) {
            var x = 0f
            var y = 0f
            var z = 0f
            for (i in 0..2) {
                val axis = head[i * 4 + column]
                x += right[i] * axis
                y += up[i] * axis
                z -= forward[i] * axis
            }
            cameraToMenu[column * 3] = x
            cameraToMenu[column * 3 + 1] = y
            cameraToMenu[column * 3 + 2] = z
        }
    }

    private fun buttonUnderGaze(): GazeAction? {
        val z = -cameraToMenu[8]
        if (z >= 0f) return null
        val x = (-cameraToMenu[6] / -z / (2 * HALF_WIDTH) + 0.5f) * WIDTH
        val y = (0.5f - -cameraToMenu[7] / -z / (2 * HALF_HEIGHT)) * HEIGHT
        return GazeAction.entries.firstOrNull { (open || it == GazeAction.MENU) && bounds(it).contains(x, y) }
    }

    private fun bounds(action: GazeAction): RectF {
        if (action == GazeAction.MENU) {
            // The area that reacts is larger than the drawing, so the small icon is easy to aim at.
            val x = WIDTH / 2f
            val y = HEIGHT - ICON / 2f
            return RectF(x - ICON_REACH, y - ICON_REACH, x + ICON_REACH, y + ICON_REACH)
        }
        val left = (action.ordinal % COLUMNS) * (WIDTH / COLUMNS).toFloat()
        val top = HEADER + (action.ordinal / COLUMNS) * ROW.toFloat()
        return RectF(left + 8, top + 8, left + WIDTH / COLUMNS - 8, top + ROW - 8)
    }

    /** Repaints [bitmap] if anything on it changed; true when it did. */
    fun redraw(): Boolean {
        val state = "$open|$hovered|$playing|$flat|$timeLabel"
        if (state == drawn) return false
        drawn = state
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        drawIcon()
        if (!open) return true
        paint.textSize = 46f
        paint.color = Color.WHITE
        paint.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        canvas.drawText(timeLabel, WIDTH / 2f, 62f, paint)
        paint.clearShadowLayer()
        for (action in GazeAction.entries - GazeAction.MENU) {
            val box = bounds(action)
            drawBack(action, box)
            paint.textSize = 40f
            val label = when {
                action == GazeAction.PLAY && playing -> "Tạm dừng"
                action == GazeAction.FLAT && flat -> "Xem 3D"
                else -> action.label
            }
            canvas.drawText(label, box.centerX(), box.centerY() + 14f, paint)
        }
        return true
    }

    /** Button background; leaves the paint ready to draw white on it. */
    private fun drawBack(action: GazeAction, box: RectF) {
        paint.color = if (action == hovered) 0xE62D7DD2.toInt() else 0xC0202020.toInt()
        canvas.drawRoundRect(box, 22f, 22f, paint)
        paint.color = Color.WHITE
    }

    /** A keyboard when the panel is closed, an X when it is open. */
    private fun drawIcon() {
        val x = WIDTH / 2f
        val y = HEIGHT - ICON / 2f
        canvas.save()
        canvas.scale(ICON / 132f, ICON / 132f, x, y) // the shapes below are drawn 132 wide
        drawBack(GazeAction.MENU, RectF(x - 66, y - 66, x + 66, y + 66))
        paint.strokeWidth = 8f
        paint.strokeCap = Paint.Cap.ROUND
        if (open) {
            canvas.drawLine(x - 30, y - 30, x + 30, y + 30, paint)
            canvas.drawLine(x - 30, y + 30, x + 30, y - 30, paint)
            canvas.restore()
            return
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 6f
        canvas.drawRoundRect(x - 50, y - 32, x + 50, y + 32, 10f, 10f, paint)
        paint.style = Paint.Style.FILL
        for (row in 0..1) {
            for (column in 0..4) canvas.drawCircle(x - 32 + column * 16, y - 14 + row * 15, 4.5f, paint)
        }
        paint.strokeWidth = 8f
        canvas.drawLine(x - 24, y + 18, x + 24, y + 18, paint)
        canvas.restore()
    }

    private fun radians(degrees: Float) = degrees * PI / 180f

    companion object {
        /** Half size of the panel, as tangents of the viewing angle. */
        const val HALF_WIDTH = 0.62f
        const val HALF_HEIGHT = HALF_WIDTH * 950 / 1024

        private const val PI = Math.PI.toFloat()
        private const val WIDTH = 1024
        private const val HEIGHT = 950
        private const val ICON = 66
        private const val ICON_REACH = 55f
        private const val HEADER = 96
        private const val ROW = 144
        private const val COLUMNS = 4
        private const val SHOW_BELOW = -50f
        private const val HIDE_ABOVE = -45f

        /** Puts the icon about 60 degrees down and the top of the panel just under the horizon. */
        private const val PANEL_PITCH = -31.9f
        private const val DWELL_MS = 2000L
        private const val REPEAT_MS = 1200L
        private const val NEVER = -1L
    }
}
