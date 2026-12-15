package pl.lunatv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import kotlin.math.min

/**
 * Wirtualny kursor sterowany pilotem (D-pad przesuwa, OK klika, krawedz ekranu przewija).
 * Przydatny na stronach logowania Amazon, ktore nie sa przystosowane do nawigacji pilotem.
 * Zdarzenia z pada (gamepad/joystick) nigdy nie sa przechwytywane - trafiaja do gry.
 */
@SuppressLint("ViewConstructor")
class CursorOverlay(context: Context) : View(context) {

    var enabledMode = false
        set(value) {
            field = value
            visibility = if (value) VISIBLE else GONE
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val radius = 9f * density
    private var cx = -1f
    private var cy = -1f
    private var touchDownTime = 0L
    private var touchDown = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    init {
        isFocusable = false
        isClickable = false
        visibility = GONE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (cx < 0) {
            cx = w / 2f; cy = h / 2f
        } else {
            cx = cx.coerceIn(0f, w - 1f); cy = cy.coerceIn(0f, h - 1f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(cx, cy, radius, fill)
        canvas.drawCircle(cx, cy, radius, stroke)
    }

    /** @return true jesli zdarzenie zostalo obsluzone przez kursor. */
    fun handleKey(e: KeyEvent, target: WebView): Boolean {
        if (!enabledMode) return false
        if (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
        var dx = 0
        var dy = 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dx = -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> dx = 1
            KeyEvent.KEYCODE_DPAD_UP -> dy = -1
            KeyEvent.KEYCODE_DPAD_DOWN -> dy = 1
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                click(e, target); return true
            }
            else -> return false
        }
        if (e.action == KeyEvent.ACTION_DOWN) {
            val step = min(8f + e.repeatCount * 5f, 48f) * density
            move(dx * step, dy * step, target)
        }
        return true
    }

    private fun move(dx: Float, dy: Float, target: WebView) {
        val nx = cx + dx
        val ny = cy + dy
        if (ny < 0f) scroll(target, 1f) else if (ny > height - 1f) scroll(target, -1f)
        cx = nx.coerceIn(0f, width - 1f)
        cy = ny.coerceIn(0f, height - 1f)
        dispatchMouse(target, MotionEvent.ACTION_HOVER_MOVE, 0f)
        invalidate()
    }

    private fun scroll(target: WebView, amount: Float) = dispatchMouse(target, MotionEvent.ACTION_SCROLL, amount)

    private fun dispatchMouse(target: WebView, action: Int, vscroll: Float) {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply {
            x = cx; y = cy; pressure = 0f; size = 1f
            if (vscroll != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, vscroll)
        }
        val ev = MotionEvent.obtain(
            now, now, action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        target.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun click(e: KeyEvent, target: WebView) {
        val now = SystemClock.uptimeMillis()
        when (e.action) {
            KeyEvent.ACTION_DOWN -> if (!touchDown && e.repeatCount == 0) {
                touchDown = true
                touchDownTime = now
                sendTouch(target, MotionEvent.ACTION_DOWN, now)
            }
            KeyEvent.ACTION_UP -> if (touchDown) {
                touchDown = false
                sendTouch(target, MotionEvent.ACTION_UP, now)
            }
        }
    }

    private fun sendTouch(target: WebView, action: Int, now: Long) {
        val ev = MotionEvent.obtain(touchDownTime, now, action, cx, cy, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        target.dispatchTouchEvent(ev)
        ev.recycle()
    }
}
