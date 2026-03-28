package com.whiteboard.palm

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * WhiteboardView – large-screen optimised drawing canvas.
 *
 * Palm-eraser logic:
 *  • A pointer is classified as a PALM when its touch-major axis exceeds
 *    PALM_TOUCH_THRESHOLD dp.  Android 10+ also reports TOOL_TYPE_PALM;
 *    we handle both so the feature works on API 26+.
 *  • While any palm pointer is down the view enters ERASE mode.
 *    All subsequent pen/finger strokes within the palm's bounding area
 *    are erased from the bitmap.
 *  • When all palms lift, the view returns to DRAW mode automatically.
 */
class WhiteboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // ── constants ────────────────────────────────────────────────────────────
    companion object {
        /** Touch-major (dp) above which a contact is treated as a palm. */
        private const val PALM_TOUCH_THRESHOLD_DP = 60f

        /** Default pen stroke width in dp. */
        const val DEFAULT_PEN_WIDTH_DP = 3f

        /** Default eraser radius in dp. */
        const val DEFAULT_ERASER_RADIUS_DP = 40f

        /** Minimum / maximum eraser radius in dp. */
        const val MIN_ERASER_RADIUS_DP = 10f
        const val MAX_ERASER_RADIUS_DP = 120f
    }

    // ── dp → px helper ───────────────────────────────────────────────────────
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val palmThresholdPx = dp(PALM_TOUCH_THRESHOLD_DP)

    // ── drawing state ────────────────────────────────────────────────────────
    enum class DrawMode { PEN, ERASER }

    /** Current tool selected from the toolbar. */
    var drawMode: DrawMode = DrawMode.PEN
        set(value) {
            field = value
            onModeChangedListener?.invoke(value)
        }

    /** Pen colour. */
    var penColor: Int = Color.BLACK
        set(value) {
            field = value
            penPaint.color = value
        }

    /** Pen stroke width in px. */
    var penWidthPx: Float = dp(DEFAULT_PEN_WIDTH_DP)
        set(value) {
            field = value
            penPaint.strokeWidth = value
        }

    /** Eraser radius in px (used by both manual eraser tool and palm eraser). */
    var eraserRadiusPx: Float = dp(DEFAULT_ERASER_RADIUS_DP)
        set(value) {
            field = value.coerceIn(dp(MIN_ERASER_RADIUS_DP), dp(MAX_ERASER_RADIUS_DP))
        }

    /** Called whenever palm-erase activates / deactivates. */
    var onPalmActiveListener: ((Boolean) -> Unit)? = null
    var onModeChangedListener: ((DrawMode) -> Unit)? = null

    // ── paints ───────────────────────────────────────────────────────────────
    private val penPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = penWidthPx
        color = penColor
    }

    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        style = Paint.Style.FILL
    }

    /** Semi-transparent ring shown under the palm while erasing. */
    private val palmIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 255, 80, 80)
        style = Paint.Style.FILL
    }
    private val palmIndicatorBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 255, 80, 80)
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }

    // ── off-screen bitmap ─────────────────────────────────────────────────────
    private lateinit var drawBitmap: Bitmap
    private lateinit var drawCanvas: Canvas

    // ── stroke tracking ───────────────────────────────────────────────────────
    /** Active pen/finger paths keyed by pointer-id. */
    private val activePaths = mutableMapOf<Int, Path>()

    /** Palm contacts currently on screen: pointerId → centre point. */
    private val activePalms = mutableMapOf<Int, PointF>()

    /** Whether palm-erase is currently active. */
    private var palmEraseActive = false
        set(value) {
            if (field != value) {
                field = value
                onPalmActiveListener?.invoke(value)
            }
        }

    // ── undo stack ────────────────────────────────────────────────────────────
    private val undoStack = ArrayDeque<Bitmap>()
    private val MAX_UNDO = 20

    // ─────────────────────────────────────────────────────────────────────────
    // Initialisation
    // ─────────────────────────────────────────────────────────────────────────

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val old = if (::drawBitmap.isInitialized) drawBitmap else null
            drawBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            drawCanvas = Canvas(drawBitmap)
            drawCanvas.drawColor(Color.WHITE)
            // Restore previous content when size changes (e.g. rotation)
            old?.let { drawCanvas.drawBitmap(it, 0f, 0f, null) }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (::drawBitmap.isInitialized) canvas.drawBitmap(drawBitmap, 0f, 0f, null)

        // Draw active pen paths (not yet committed to bitmap)
        for (path in activePaths.values) canvas.drawPath(path, penPaint)

        // Draw palm indicators
        for ((_, centre) in activePalms) {
            canvas.drawCircle(centre.x, centre.y, eraserRadiusPx, palmIndicatorPaint)
            canvas.drawCircle(centre.x, centre.y, eraserRadiusPx, palmIndicatorBorderPaint)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Touch handling
    // ─────────────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)

        when (actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isPalm(event, actionIndex)) {
                    handlePalmDown(event, actionIndex, pointerId)
                } else {
                    // Cancel any in-progress pen stroke for this pointer if
                    // palm suddenly activated
                    handlePenDown(event, actionIndex, pointerId)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                // Iterate all active pointers
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    if (activePalms.containsKey(pid)) {
                        handlePalmMove(event, i, pid)
                    } else if (activePaths.containsKey(pid)) {
                        handlePenMove(event, i, pid)
                    } else if (isPalm(event, i)) {
                        // Pointer that started as finger but grew into palm
                        activePaths.remove(pid)
                        handlePalmDown(event, i, pid)
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                if (activePalms.containsKey(pointerId)) {
                    handlePalmUp(pointerId)
                } else {
                    handlePenUp(event, actionIndex, pointerId)
                }
            }

            MotionEvent.ACTION_CANCEL -> cancelAll()
        }

        invalidate()
        return true
    }

    // ── palm helpers ─────────────────────────────────────────────────────────

    /**
     * Returns true if the pointer at [index] should be treated as a palm.
     * Uses TOOL_TYPE_PALM (API 29) first, falls back to touch-major size.
     */
    private fun isPalm(event: MotionEvent, index: Int): Boolean {
        // Android 10+ explicit palm detection
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            if (event.getToolType(index) == MotionEvent.TOOL_TYPE_PALM) return true
        }
        // Heuristic: large contact area → palm
        val touchMajor = event.getTouchMajor(index)
        return touchMajor >= palmThresholdPx
    }

    private fun handlePalmDown(event: MotionEvent, index: Int, pointerId: Int) {
        activePalms[pointerId] = PointF(event.getX(index), event.getY(index))
        // Discard any drawing path this pointer started as
        activePaths.remove(pointerId)
        palmEraseActive = true
        // Erase immediately at contact point
        eraseAt(event.getX(index), event.getY(index))
    }

    private fun handlePalmMove(event: MotionEvent, index: Int, pointerId: Int) {
        val x = event.getX(index)
        val y = event.getY(index)
        activePalms[pointerId] = PointF(x, y)
        eraseAt(x, y)
    }

    private fun handlePalmUp(pointerId: Int) {
        activePalms.remove(pointerId)
        if (activePalms.isEmpty()) palmEraseActive = false
    }

    private fun eraseAt(x: Float, y: Float) {
        if (!::drawCanvas.isInitialized) return
        drawCanvas.drawCircle(x, y, eraserRadiusPx, eraserPaint)
    }

    // ── pen helpers ──────────────────────────────────────────────────────────

    private fun handlePenDown(event: MotionEvent, index: Int, pointerId: Int) {
        // Ignore pen/finger when palm is active (palm rejection)
        if (palmEraseActive) return

        val x = event.getX(index)
        val y = event.getY(index)
        when (drawMode) {
            DrawMode.PEN -> {
                saveUndoSnapshot()
                val path = Path().also { it.moveTo(x, y) }
                activePaths[pointerId] = path
            }
            DrawMode.ERASER -> {
                saveUndoSnapshot()
                eraseAt(x, y)
            }
        }
    }

    private fun handlePenMove(event: MotionEvent, index: Int, pointerId: Int) {
        if (palmEraseActive) return
        val x = event.getX(index)
        val y = event.getY(index)
        when (drawMode) {
            DrawMode.PEN -> activePaths[pointerId]?.lineTo(x, y)
            DrawMode.ERASER -> eraseAt(x, y)
        }
    }

    private fun handlePenUp(event: MotionEvent, index: Int, pointerId: Int) {
        val path = activePaths.remove(pointerId) ?: return
        // Commit path to bitmap
        drawCanvas.drawPath(path, penPaint)
    }

    private fun cancelAll() {
        activePaths.clear()
        activePalms.clear()
        palmEraseActive = false
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Undo / Clear
    // ─────────────────────────────────────────────────────────────────────────

    private fun saveUndoSnapshot() {
        if (undoStack.size >= MAX_UNDO) undoStack.removeFirst()
        undoStack.addLast(drawBitmap.copy(Bitmap.Config.ARGB_8888, false))
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeLast()
        drawCanvas.drawBitmap(prev, 0f, 0f, null)
        prev.recycle()
        invalidate()
    }

    fun clearAll() {
        saveUndoSnapshot()
        drawCanvas.drawColor(Color.WHITE, PorterDuff.Mode.SRC)
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Export
    // ─────────────────────────────────────────────────────────────────────────

    fun getBitmap(): Bitmap = drawBitmap.copy(Bitmap.Config.ARGB_8888, false)
}
