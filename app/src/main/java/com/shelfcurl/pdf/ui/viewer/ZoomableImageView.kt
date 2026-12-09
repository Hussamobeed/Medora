package com.shelfcurl.pdf.ui.viewer

import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

/**
 * Memory-safe AppCompatImageView supporting pinch-to-zoom, double-tap zoom,
 * pan gestures, and 90-degree rotation while preserving original aspect ratio.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    private val matrixValues = FloatArray(9)
    private val imageMatrixLocal = Matrix()
    private var currentScale = 1f
    private var minScale = 1f
    private var maxScale = 6f
    private var rotationDegrees = 0f
    private val lastTouch = PointF()
    private var isDragging = false

    init {
        scaleType = ScaleType.MATRIX
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (currentScale * detector.scaleFactor).coerceIn(minScale, maxScale)
            val factor = target / currentScale
            currentScale = target
            imageMatrixLocal.postScale(factor, factor, detector.focusX, detector.focusY)
            imageMatrix = imageMatrixLocal
            parent?.requestDisallowInterceptTouchEvent(currentScale > minScale * 1.05f)
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale > minScale * 1.15f) {
                resetTransform()
            } else {
                val target = minScale * 2.5f
                val factor = target / currentScale
                currentScale = target
                imageMatrixLocal.postScale(factor, factor, e.x, e.y)
                imageMatrix = imageMatrixLocal
            }
            parent?.requestDisallowInterceptTouchEvent(currentScale > minScale * 1.05f)
            return true
        }
    })

    fun rotate90() {
        rotationDegrees = (rotationDegrees + 90f) % 360f
        resetTransform()
    }

    fun resetTransform() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val dw = d.intrinsicWidth.toFloat().coerceAtLeast(1f)
        val dh = d.intrinsicHeight.toFloat().coerceAtLeast(1f)
        val rotatedSwap = rotationDegrees == 90f || rotationDegrees == 270f
        val effW = if (rotatedSwap) dh else dw
        val effH = if (rotatedSwap) dw else dh

        val fitScale = min(vw / effW, vh / effH)
        minScale = fitScale
        currentScale = fitScale

        imageMatrixLocal.reset()
        imageMatrixLocal.postTranslate(-dw / 2f, -dh / 2f)
        imageMatrixLocal.postRotate(rotationDegrees)
        imageMatrixLocal.postScale(fitScale, fitScale)
        imageMatrixLocal.postTranslate(vw / 2f, vh / 2f)
        imageMatrix = imageMatrixLocal
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetTransform()
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        post { resetTransform() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(currentScale > minScale * 1.05f)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && currentScale > minScale * 1.05f && !scaleDetector.isInProgress) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    imageMatrixLocal.postTranslate(dx, dy)
                    imageMatrix = imageMatrixLocal
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return true
    }
}
