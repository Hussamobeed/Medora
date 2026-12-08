package com.shelfcurl.pdf.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.shelfcurl.pdf.model.HighlightItem
import com.shelfcurl.pdf.model.NormalizedRect
import com.shelfcurl.pdf.model.PdfWord
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * PDF reader view combining:
 * - Smooth Sidebooks-style 3D cylindrical page-curl with dual-page pre-caching (zero flicker)
 * - Smooth pinch-to-zoom & pan
 * - Long-press word selection with draggable start/end handles & highlight overlays
 */
class PageCurlPdfView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onPageTurnRequested(delta: Int)
        fun onSingleTapCenter()
        fun onSelectionChanged(selectedText: String, rects: List<NormalizedRect>, anchorViewRect: RectF?)
        fun onHighlightTapped(highlight: HighlightItem)
    }

    var listener: Listener? = null
    var usePageCurl: Boolean = true
    var rtlReading: Boolean = false

    private var prevBitmap: Bitmap? = null
    private var currentBitmap: Bitmap? = null
    private var nextBitmap: Bitmap? = null
    private var words: List<PdfWord> = emptyList()
    private var highlights: List<HighlightItem> = emptyList()

    // Selection state
    private var selStartIdx: Int = -1
    private var selEndIdx: Int = -1
    private var draggingHandle: Int = 0 // 0=none, 1=start, 2=end

    // Zoom & pan state
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f

    // Page-curl animation state
    private var isCurling = false
    private var curlDirection = 0 // +1 = next page, -1 = prev page
    private var curlProgress = 0f // 0f = flat, 1f = fully turned
    private var curlTouchY = 0f
    private var curlAnimator: ValueAnimator? = null
    private var dragStartX = 0f
    private var isDraggingCurl = false

    private val pageRect = RectF()
    private val mirrorMatrix = Matrix()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flapShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spineEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 0, 0, 0)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val backPageTintPaint = Paint().apply { color = Color.argb(185, 248, 245, 238) }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 37, 99, 235) }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2563EB") }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prev = zoomScale
            zoomScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 4f)
            if (zoomScale == 1f) {
                panX = 0f
                panY = 0f
            } else if (zoomScale != prev) {
                val factor = zoomScale / prev
                panX = (panX - detector.focusX + width / 2f) * factor + detector.focusX - width / 2f
                panY = (panY - detector.focusY + height / 2f) * factor + detector.focusY - height / 2f
                clampPan()
            }
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoomScale > 1.05f) {
                zoomScale = 1f
                panX = 0f
                panY = 0f
            } else {
                zoomScale = 2.2f
                panX = (width / 2f - e.x) * 1.2f
                panY = (height / 2f - e.y) * 1.2f
                clampPan()
            }
            notifySelectionAnchor()
            invalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (isCurling) return
            val hit = findWordAt(e.x, e.y)
            if (hit != null) {
                selStartIdx = hit.index
                selEndIdx = hit.index
                notifySelectionAnchor()
                invalidate()
            }
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (hasSelection()) {
                clearSelection()
                return true
            }
            val tappedHighlight = findHighlightAt(e.x, e.y)
            if (tappedHighlight != null) {
                listener?.onHighlightTapped(tappedHighlight)
                return true
            }
            if (zoomScale <= 1.05f) {
                val edgeZone = width * 0.18f
                when {
                    e.x < edgeZone -> animatePageTurn(if (rtlReading) 1 else -1, e.y)
                    e.x > width - edgeZone -> animatePageTurn(if (rtlReading) -1 else 1, e.y)
                    else -> listener?.onSingleTapCenter()
                }
            } else {
                listener?.onSingleTapCenter()
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (zoomScale > 1.05f && draggingHandle == 0 && !isDraggingCurl) {
                panX -= distanceX
                panY -= distanceY
                clampPan()
                notifySelectionAnchor()
                invalidate()
                return true
            }
            return false
        }
    })

    fun setPageData(
        bitmap: Bitmap?,
        prevPageBitmap: Bitmap?,
        nextPageBitmap: Bitmap?,
        pageWords: List<PdfWord>,
        pageHighlights: List<HighlightItem>
    ) {
        currentBitmap = bitmap
        prevBitmap = prevPageBitmap
        nextBitmap = nextPageBitmap
        words = pageWords
        highlights = pageHighlights
        clearSelection(notify = false)
        zoomScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    fun updateHighlights(pageHighlights: List<HighlightItem>) {
        highlights = pageHighlights
        invalidate()
    }

    fun clearSelection(notify: Boolean = true) {
        if (selStartIdx == -1 && selEndIdx == -1) return
        selStartIdx = -1
        selEndIdx = -1
        draggingHandle = 0
        if (notify) listener?.onSelectionChanged("", emptyList(), null)
        invalidate()
    }

    fun hasSelection(): Boolean = selStartIdx >= 0 && selEndIdx >= 0

    private fun canTurn(delta: Int): Boolean {
        return if (delta > 0) nextBitmap != null else prevBitmap != null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                draggingHandle = hitTestHandle(event.x, event.y)
                dragStartX = event.x
                curlTouchY = event.y
                isDraggingCurl = false
                if (draggingHandle != 0) return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle != 0) {
                    val word = findNearestWord(event.x, event.y)
                    if (word != null) {
                        if (draggingHandle == 1) {
                            selStartIdx = min(word.index, selEndIdx)
                        } else {
                            selEndIdx = max(word.index, selStartIdx)
                        }
                        notifySelectionAnchor()
                        invalidate()
                    }
                    return true
                }

                if (zoomScale <= 1.05f && !hasSelection() && !isCurling) {
                    val dx = event.x - dragStartX
                    if (!isDraggingCurl && abs(dx) > 24f) {
                        val candidateDir = if (dx < 0) {
                            if (rtlReading) -1 else 1
                        } else {
                            if (rtlReading) 1 else -1
                        }
                        if (canTurn(candidateDir)) {
                            isDraggingCurl = true
                            curlDirection = candidateDir
                            isCurling = true
                        }
                    }
                }

                if (isDraggingCurl) {
                    curlTouchY = event.y
                    val dx = abs(event.x - dragStartX)
                    curlProgress = (dx / (width * 0.85f)).coerceIn(0.01f, 1f)
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingHandle != 0) {
                    draggingHandle = 0
                    notifySelectionAnchor()
                    return true
                }
                if (isDraggingCurl) {
                    isDraggingCurl = false
                    val complete = curlProgress > 0.22f
                    finishCurlAnimation(complete)
                    return true
                }
            }
        }

        return gestureDetector.onTouchEvent(event) || true
    }

    fun animatePageTurn(delta: Int, touchY: Float = height * 0.65f) {
        if (isCurling || !canTurn(delta)) return
        if (!usePageCurl) {
            promoteBitmapImmediately(delta)
            listener?.onPageTurnRequested(delta)
            return
        }
        curlDirection = delta
        curlTouchY = touchY
        curlProgress = 0.02f
        isCurling = true
        finishCurlAnimation(complete = true)
    }

    private fun promoteBitmapImmediately(delta: Int) {
        val target = if (delta > 0) nextBitmap else prevBitmap
        if (target != null && !target.isRecycled) {
            if (delta > 0) {
                prevBitmap = currentBitmap
                currentBitmap = target
                nextBitmap = null
            } else {
                nextBitmap = currentBitmap
                currentBitmap = target
                prevBitmap = null
            }
            words = emptyList()
            highlights = emptyList()
            clearSelection(notify = false)
            invalidate()
        }
    }

    private fun finishCurlAnimation(complete: Boolean) {
        curlAnimator?.cancel()
        val target = if (complete) 1f else 0f
        val remaining = abs(target - curlProgress)
        val durationMs = (320L * remaining).toLong().coerceIn(140L, 320L)

        curlAnimator = ValueAnimator.ofFloat(curlProgress, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { anim ->
                curlProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    val dir = curlDirection
                    isCurling = false
                    curlProgress = 0f
                    if (complete) {
                        // Promote immediately on UI thread to avoid any flicker/jitter
                        promoteBitmapImmediately(dir)
                        listener?.onPageTurnRequested(dir)
                    } else {
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = currentBitmap ?: return
        if (bmp.isRecycled) return
        computePageRect(bmp)

        if (isCurling && usePageCurl) {
            drawPageCurl(canvas, bmp)
            return
        }

        canvas.drawBitmap(bmp, null, pageRect, bitmapPaint)
        drawHighlights(canvas)
        drawSelection(canvas)
    }

    private fun drawPageCurl(canvas: Canvas, frontBmp: Bitmap) {
        val underBmp = if (curlDirection > 0) nextBitmap else prevBitmap
        if (underBmp != null && !underBmp.isRecycled) {
            canvas.drawBitmap(underBmp, null, pageRect, bitmapPaint)
        } else {
            canvas.drawColor(Color.parseColor("#F2EFE9"))
        }

        val w = pageRect.width()
        val p = curlProgress.coerceIn(0f, 1f)

        // Smooth cylindrical fold line that sweeps cleanly across the page
        val foldX = if (curlDirection > 0) {
            pageRect.right - w * p * 1.15f
        } else {
            pageRect.left + w * p * 1.15f
        }

        // Strong diagonal corner-lift angle (bottom corner by default, or top corner if touched in upper half)
        val cornerSign = if (curlTouchY < pageRect.centerY()) -1f else 1f
        val distFromCenter = abs(curlTouchY - pageRect.centerY()) / pageRect.height().coerceAtLeast(1f)
        val tiltMagnitude = (w * (0.34f + distFromCenter * 0.22f)) * (0.45f + 0.55f * sin(p * Math.PI * 0.85f).toFloat())
        val tilt = cornerSign * tiltMagnitude

        val topX = if (curlDirection > 0) foldX + tilt else foldX - tilt
        val botX = if (curlDirection > 0) foldX - tilt else foldX + tilt

        canvas.save()
        canvas.clipRect(pageRect)

        // 1. Draw remaining flat portion of the current page
        val frontPath = Path().apply {
            if (curlDirection > 0) {
                moveTo(pageRect.left, pageRect.top)
                lineTo(topX, pageRect.top)
                lineTo(botX, pageRect.bottom)
                lineTo(pageRect.left, pageRect.bottom)
            } else {
                moveTo(topX, pageRect.top)
                lineTo(pageRect.right, pageRect.top)
                lineTo(pageRect.right, pageRect.bottom)
                lineTo(botX, pageRect.bottom)
            }
            close()
        }

        canvas.save()
        canvas.clipPath(frontPath)
        canvas.drawBitmap(frontBmp, null, pageRect, bitmapPaint)
        drawHighlights(canvas)
        canvas.restore()

        // 2. Soft drop shadow cast by the lifted curl onto the underlying page
        val shadowWidth = (56f * sin(p * Math.PI).toFloat()).coerceAtLeast(18f)
        val midFoldX = (topX + botX) * 0.5f
        shadowPaint.shader = if (curlDirection > 0) {
            LinearGradient(
                midFoldX, 0f, midFoldX + shadowWidth, 0f,
                Color.argb(115, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                midFoldX - shadowWidth, 0f, midFoldX, 0f,
                Color.TRANSPARENT, Color.argb(115, 0, 0, 0), Shader.TileMode.CLAMP
            )
        }
        val shadowPath = Path().apply {
            if (curlDirection > 0) {
                moveTo(topX, pageRect.top)
                lineTo(topX + shadowWidth, pageRect.top)
                lineTo(botX + shadowWidth, pageRect.bottom)
                lineTo(botX, pageRect.bottom)
            } else {
                moveTo(topX - shadowWidth, pageRect.top)
                lineTo(topX, pageRect.top)
                lineTo(botX, pageRect.bottom)
                lineTo(botX - shadowWidth, pageRect.bottom)
            }
            close()
        }
        canvas.drawPath(shadowPath, shadowPaint)

        // 3. Curled back-of-page flap with true mirrored page content + cylindrical shading
        val flapWidth = (w * p * 0.45f * (1f - p * 0.35f)).coerceAtLeast(14f)
        val flapPath = Path().apply {
            if (curlDirection > 0) {
                moveTo(topX, pageRect.top)
                lineTo(topX - flapWidth, pageRect.top)
                lineTo(botX - flapWidth, pageRect.bottom)
                lineTo(botX, pageRect.bottom)
            } else {
                moveTo(topX, pageRect.top)
                lineTo(topX + flapWidth, pageRect.top)
                lineTo(botX + flapWidth, pageRect.bottom)
                lineTo(botX, pageRect.bottom)
            }
            close()
        }

        canvas.save()
        canvas.clipPath(flapPath)

        // Mirror the turning page across the fold line
        val foldAngleDeg = Math.toDegrees(atan2((botX - topX).toDouble(), pageRect.height().toDouble())).toFloat()
        mirrorMatrix.reset()
        mirrorMatrix.setScale(-1f, 1f, midFoldX, pageRect.centerY())
        if (abs(foldAngleDeg) > 0.1f) {
            mirrorMatrix.postRotate(-foldAngleDeg * 2f, midFoldX, pageRect.centerY())
        }
        canvas.concat(mirrorMatrix)
        canvas.drawBitmap(frontBmp, null, pageRect, bitmapPaint)
        canvas.restore()

        // Translucent paper-back tint + cylindrical highlight/shadow on the flap
        canvas.save()
        canvas.clipPath(flapPath)
        canvas.drawPath(flapPath, backPageTintPaint)
        flapShadePaint.shader = if (curlDirection > 0) {
            LinearGradient(
                midFoldX - flapWidth, 0f, midFoldX, 0f,
                intArrayOf(Color.argb(75, 0, 0, 0), Color.argb(35, 255, 255, 255), Color.argb(60, 0, 0, 0)),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                midFoldX, 0f, midFoldX + flapWidth, 0f,
                intArrayOf(Color.argb(60, 0, 0, 0), Color.argb(35, 255, 255, 255), Color.argb(75, 0, 0, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(flapPath, flapShadePaint)
        canvas.restore()

        // Crisp fold-edge line
        canvas.drawLine(topX, pageRect.top, botX, pageRect.bottom, spineEdgePaint)
        canvas.restore()
    }

    private fun drawHighlights(canvas: Canvas) {
        for (hl in highlights) {
            highlightPaint.color = hl.colorInt
            for (r in hl.rects) {
                canvas.drawRect(denormalize(r), highlightPaint)
            }
        }
    }

    private fun drawSelection(canvas: Canvas) {
        if (!hasSelection() || words.isEmpty()) return
        val lo = min(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        val hi = max(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        for (i in lo..hi) {
            canvas.drawRect(denormalize(words[i].rect), selectionPaint)
        }

        val startRect = denormalize(words[lo].rect)
        val endRect = denormalize(words[hi].rect)
        drawHandle(canvas, startRect.left, startRect.bottom, isStart = true)
        drawHandle(canvas, endRect.right, endRect.bottom, isStart = false)
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float, isStart: Boolean) {
        val r = 16f
        val cx = if (isStart) x - r * 0.4f else x + r * 0.4f
        val cy = y + r * 1.1f
        canvas.drawCircle(cx, cy, r, handlePaint)
        canvas.drawCircle(cx, cy, r, handleStrokePaint)
    }

    private fun hitTestHandle(x: Float, y: Float): Int {
        if (!hasSelection() || words.isEmpty()) return 0
        val lo = min(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        val hi = max(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        val startRect = denormalize(words[lo].rect)
        val endRect = denormalize(words[hi].rect)

        val r = 16f
        val sDist = hypot(x - (startRect.left - r * 0.4f), y - (startRect.bottom + r * 1.1f))
        if (sDist <= 48f) return 1
        val eDist = hypot(x - (endRect.right + r * 0.4f), y - (endRect.bottom + r * 1.1f))
        if (eDist <= 48f) return 2
        return 0
    }

    private fun computePageRect(bmp: Bitmap) {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)
        val baseScale = min(vw / bw, vh / bh)
        val drawW = bw * baseScale * zoomScale
        val drawH = bh * baseScale * zoomScale
        val cx = vw / 2f + panX
        val cy = vh / 2f + panY
        pageRect.set(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f)
    }

    private fun clampPan() {
        val maxPanX = (width * (zoomScale - 1f)) * 0.55f
        val maxPanY = (height * (zoomScale - 1f)) * 0.55f
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
    }

    private fun denormalize(nr: NormalizedRect): RectF = RectF(
        pageRect.left + nr.left * pageRect.width(),
        pageRect.top + nr.top * pageRect.height(),
        pageRect.left + nr.right * pageRect.width(),
        pageRect.top + nr.bottom * pageRect.height()
    )

    private fun findWordAt(x: Float, y: Float): PdfWord? {
        for (w in words) {
            val r = denormalize(w.rect)
            r.inset(-12f, -12f)
            if (r.contains(x, y)) return w
        }
        return findNearestWord(x, y, maxDist = 70f)
    }

    private fun findNearestWord(x: Float, y: Float, maxDist: Float = 180f): PdfWord? {
        var best: PdfWord? = null
        var bestDist = maxDist
        for (w in words) {
            val r = denormalize(w.rect)
            val d = hypot(x - r.centerX(), y - r.centerY())
            if (d < bestDist) {
                bestDist = d
                best = w
            }
        }
        return best
    }

    private fun findHighlightAt(x: Float, y: Float): HighlightItem? {
        for (hl in highlights) {
            for (nr in hl.rects) {
                if (denormalize(nr).contains(x, y)) return hl
            }
        }
        return null
    }

    private fun notifySelectionAnchor() {
        if (!hasSelection() || words.isEmpty()) {
            listener?.onSelectionChanged("", emptyList(), null)
            return
        }
        val lo = min(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        val hi = max(selStartIdx, selEndIdx).coerceIn(0, words.lastIndex)
        val slice = words.subList(lo, hi + 1)
        val text = slice.joinToString(" ") { it.text }
        val rects = mergeLineRects(slice.map { it.rect })
        val union = RectF()
        rects.forEachIndexed { idx, nr ->
            val dr = denormalize(nr)
            if (idx == 0) union.set(dr) else union.union(dr)
        }
        listener?.onSelectionChanged(text, rects, union)
    }

    private fun mergeLineRects(raw: List<NormalizedRect>): List<NormalizedRect> {
        if (raw.isEmpty()) return emptyList()
        val merged = mutableListOf<NormalizedRect>()
        var current = raw[0]
        for (i in 1 until raw.size) {
            val next = raw[i]
            val sameLine = abs(current.top - next.top) < 0.015f && abs(current.bottom - next.bottom) < 0.015f
            if (sameLine) {
                current = NormalizedRect(
                    left = min(current.left, next.left),
                    top = min(current.top, next.top),
                    right = max(current.right, next.right),
                    bottom = max(current.bottom, next.bottom)
                )
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }
}
