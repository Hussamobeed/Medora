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
    private var handleOffsetX = 0f
    private var handleOffsetY = 0f

    // Zoom & pan state
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f

    // Page-curl animation state
    private var isCurling = false
    private var curlDirection = 0 // +1 = next page, -1 = prev page
    private var curlFromTop = false
    private var curlFingerX = 0f
    private var curlFingerY = 0f
    private var animStartX = 0f
    private var animStartY = 0f
    private var animEndX = 0f
    private var animEndY = 0f
    private var curlProgress = 0f // 0f = start, 1f = end
    private var curlAnimator: ValueAnimator? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var isDraggingCurl = false

    private val pageRect = RectF()
    private val mirrorMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private val keepHalfPath = Path()
    private val peelHalfPath = Path()
    private val reflectedPagePath = Path()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flapShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spineEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(55, 60, 45, 30)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val backPageTintPaint = Paint().apply { color = Color.argb(200, 248, 245, 238) }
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

    fun previewHighlightColor(color: Int) {
        selectionPaint.color = color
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

    fun localSearchContext(): String {
        if (!hasSelection()) return ""
        return words.subList((selStartIdx - 24).coerceAtLeast(0), (selEndIdx + 25).coerceAtMost(words.size))
            .joinToString(" ") { it.text }.take(1200)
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
                dragStartY = event.y
                curlFingerX = event.x
                curlFingerY = event.y
                isDraggingCurl = false
                if (draggingHandle != 0) {
                    val wordIndex = if (draggingHandle == 1) selStartIdx else selEndIdx
                    val box = denormalize(words[wordIndex].rect)
                    val edgeX = if (draggingHandle == 1) box.left else box.right
                    handleOffsetX = event.x - edgeX
                    handleOffsetY = event.y - box.centerY()
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle != 0) {
                    val word = findNearestWord(event.x - handleOffsetX, event.y - handleOffsetY)
                    if (word != null) {
                        val fixed = if (draggingHandle == 1) selEndIdx else selStartIdx
                        selStartIdx = min(word.index, fixed)
                        selEndIdx = max(word.index, fixed)
                        if (word.index != fixed) draggingHandle = if (word.index < fixed) 1 else 2
                        notifySelectionAnchor()
                        invalidate()
                    }
                    return true
                }

                if (zoomScale <= 1.05f && !hasSelection() && !isCurling) {
                    val dx = event.x - dragStartX
                    if (!isDraggingCurl && abs(dx) > 20f) {
                        val candidateDir = if (dx < 0) {
                            if (rtlReading) -1 else 1
                        } else {
                            if (rtlReading) 1 else -1
                        }
                        if (canTurn(candidateDir)) {
                            isDraggingCurl = true
                            curlDirection = candidateDir
                            val topThreshold = pageRect.top + pageRect.height() * 0.25f
                            curlFromTop = dragStartY < topThreshold
                            isCurling = true
                        }
                    }
                }

                if (isDraggingCurl) {
                    updateFingerCurlPosition(event.x, event.y)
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
                    val movedDist = abs(curlFingerX - cornerX())
                    val complete = movedDist > pageRect.width() * 0.24f
                    finishCurlAnimation(complete)
                    return true
                }
            }
        }

        return gestureDetector.onTouchEvent(event) || true
    }

    private fun cornerX(): Float = if (curlDirection > 0) pageRect.right else pageRect.left

    private fun cornerY(): Float = if (curlFromTop) pageRect.top else pageRect.bottom

    private fun updateFingerCurlPosition(touchX: Float, touchY: Float) {
        val cx = cornerX()
        val cy = cornerY()
        val w = pageRect.width().coerceAtLeast(1f)
        val h = pageRect.height().coerceAtLeast(1f)

        val dragDx = touchX - dragStartX
        val dragDy = touchY - dragStartY
        val defaultLiftY = if (curlFromTop) h * 0.08f else -h * 0.08f

        var ax = cx + dragDx * 1.15f
        var ay = cy + defaultLiftY + dragDy * 0.85f

        // Constrain to spine radius so the paper sheet never stretches unnaturally
        val spineX = if (curlDirection > 0) pageRect.left else pageRect.right
        val vx = ax - spineX
        val vy = ay - cy
        val distFromSpine = hypot(vx, vy)
        if (distFromSpine > w) {
            val scale = w / distFromSpine
            ax = spineX + vx * scale
            ay = cy + vy * scale
        }

        ay = if (curlFromTop) {
            ay.coerceIn(pageRect.top + 8f, pageRect.bottom - h * 0.18f)
        } else {
            ay.coerceIn(pageRect.top + h * 0.18f, pageRect.bottom - 8f)
        }

        curlFingerX = ax
        curlFingerY = ay
    }

    fun animatePageTurn(delta: Int, touchY: Float = height * 0.75f) {
        if (isCurling || !canTurn(delta)) return
        if (!usePageCurl) {
            promoteBitmapImmediately(delta)
            listener?.onPageTurnRequested(delta)
            return
        }
        currentBitmap?.let { computePageRect(it) }
        curlDirection = delta
        curlFromTop = touchY < pageRect.top + pageRect.height() * 0.25f
        val cx = cornerX()
        val cy = cornerY()
        val h = pageRect.height().coerceAtLeast(1f)
        val dirSign = if (delta > 0) -1f else 1f
        curlFingerX = cx + dirSign * 18f
        curlFingerY = cy + if (curlFromTop) h * 0.08f else -h * 0.08f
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
        val cx = cornerX()
        val cy = cornerY()
        val w = pageRect.width().coerceAtLeast(1f)
        val h = pageRect.height().coerceAtLeast(1f)
        val dirSign = if (curlDirection > 0) -1f else 1f

        animStartX = curlFingerX
        animStartY = curlFingerY
        if (complete) {
            // Sweep corner cleanly past the spine so 100% of the page peels away
            animEndX = cx + dirSign * (w * 2.35f + h * 0.45f)
            animEndY = cy + if (curlFromTop) h * 0.14f else -h * 0.14f
        } else {
            animEndX = cx + dirSign * 4f
            animEndY = cy + if (curlFromTop) 4f else -4f
        }

        val travelDist = hypot(animEndX - animStartX, animEndY - animStartY)
        val durationMs = (travelDist / w.coerceAtLeast(1f) * 210L).toLong().coerceIn(180L, 380L)

        curlProgress = 0f
        curlAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                curlProgress = t
                val arc = sin(t * Math.PI).toFloat() * (h * 0.06f)
                val arcY = if (curlFromTop) arc else -arc
                curlFingerX = animStartX + (animEndX - animStartX) * t
                curlFingerY = animStartY + (animEndY - animStartY) * t + arcY
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    val dir = curlDirection
                    isCurling = false
                    curlProgress = 0f
                    if (complete) {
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
            canvas.drawColor(context.getColor(com.shelfcurl.pdf.R.color.reader_bg))
        }

        val cx = cornerX()
        val cy = cornerY()
        val ax = curlFingerX
        val ay = curlFingerY

        val dx = cx - ax
        val dy = cy - ay
        val dist = hypot(dx, dy)
        if (dist < 4f) {
            canvas.drawBitmap(frontBmp, null, pageRect, bitmapPaint)
            drawHighlights(canvas)
            return
        }

        // Exact perpendicular bisector L_fold of segment A -> C
        val mx = (ax + cx) * 0.5f
        val my = (ay + cy) * 0.5f
        val nx = dx / dist
        val ny = dy / dist
        val tx = -ny
        val ty = nx

        val extent = max(width, height).toFloat() * 4f
        val p1x = mx - tx * extent
        val p1y = my - ty * extent
        val p2x = mx + tx * extent
        val p2y = my + ty * extent

        keepHalfPath.reset()
        keepHalfPath.moveTo(p1x, p1y)
        keepHalfPath.lineTo(p2x, p2y)
        keepHalfPath.lineTo(p2x - nx * extent, p2y - ny * extent)
        keepHalfPath.lineTo(p1x - nx * extent, p1y - ny * extent)
        keepHalfPath.close()

        peelHalfPath.reset()
        peelHalfPath.moveTo(p1x, p1y)
        peelHalfPath.lineTo(p2x, p2y)
        peelHalfPath.lineTo(p2x + nx * extent, p2y + ny * extent)
        peelHalfPath.lineTo(p1x + nx * extent, p1y + ny * extent)
        peelHalfPath.close()

        // 1. Cast soft perpendicular drop shadow onto the revealed underlying page (+n side)
        val shadowW = (dist * 0.22f).coerceIn(24f, 96f)
        shadowPaint.shader = LinearGradient(
            mx, my, mx + nx * shadowW, my + ny * shadowW,
            intArrayOf(Color.argb(135, 0, 0, 0), Color.argb(45, 0, 0, 0), Color.TRANSPARENT),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.clipRect(pageRect)
        canvas.clipPath(peelHalfPath)
        canvas.drawPaint(shadowPaint)
        canvas.restore()

        // 2. Draw remaining flat front page + subtle under-flap shadow (-n side)
        val underShadowW = (dist * 0.14f).coerceIn(14f, 48f)
        canvas.save()
        canvas.clipRect(pageRect)
        canvas.clipPath(keepHalfPath)
        canvas.drawBitmap(frontBmp, null, pageRect, bitmapPaint)
        drawHighlights(canvas)
        shadowPaint.shader = LinearGradient(
            mx, my, mx - nx * underShadowW, my - ny * underShadowW,
            Color.argb(65, 0, 0, 0),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawPaint(shadowPaint)
        canvas.restore()

        // 3. Exact affine reflection matrix across L_fold for the turned-over back-of-page flap
        val c = nx * mx + ny * my
        matrixValues[0] = 1f - 2f * nx * nx
        matrixValues[1] = -2f * nx * ny
        matrixValues[2] = 2f * nx * c
        matrixValues[3] = -2f * nx * ny
        matrixValues[4] = 1f - 2f * ny * ny
        matrixValues[5] = 2f * ny * c
        matrixValues[6] = 0f
        matrixValues[7] = 0f
        matrixValues[8] = 1f
        mirrorMatrix.setValues(matrixValues)

        reflectedPagePath.reset()
        reflectedPagePath.addRect(pageRect, Path.Direction.CW)
        reflectedPagePath.transform(mirrorMatrix)

        canvas.save()
        canvas.clipPath(keepHalfPath)
        canvas.clipPath(reflectedPagePath)

        canvas.save()
        canvas.concat(mirrorMatrix)
        canvas.drawBitmap(frontBmp, null, pageRect, bitmapPaint)
        canvas.restore()

        // Warm translucent paper-back veil & perpendicular cylindrical 3D shading (-n side)
        canvas.drawPaint(backPageTintPaint)
        val curlRadius = (dist * 0.5f).coerceAtLeast(24f)
        flapShadePaint.shader = LinearGradient(
            mx, my, mx - nx * curlRadius, my - ny * curlRadius,
            intArrayOf(
                Color.argb(75, 0, 0, 0),
                Color.argb(55, 255, 255, 255),
                Color.argb(10, 255, 255, 255),
                Color.argb(45, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.22f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPaint(flapShadePaint)
        canvas.restore()

        // Crisp subtle fold line clipped to the page
        canvas.save()
        canvas.clipRect(pageRect)
        canvas.drawLine(p1x, p1y, p2x, p2y, spineEdgePaint)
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
        val r = 7f * resources.displayMetrics.density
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

        val r = 7f * resources.displayMetrics.density
        val sDist = hypot(x - (startRect.left - r * 0.4f), y - (startRect.bottom + r * 1.1f))
        val eDist = hypot(x - (endRect.right + r * 0.4f), y - (endRect.bottom + r * 1.1f))
        val hitRadius = 30 * resources.displayMetrics.density
        if (min(sDist, eDist) > hitRadius) return 0
        return if (sDist <= eDist) 1 else 2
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
        if (!pageRect.contains(x, y)) return null
        return findNearestWord(x, y, maxDist = 12 * resources.displayMetrics.density)
    }

    private fun findNearestWord(x: Float, y: Float, maxDist: Float = 180f): PdfWord? {
        var best: PdfWord? = null
        var bestDist = maxDist
        for (w in words) {
            val r = denormalize(w.rect)
            val d = hypot(x - x.coerceIn(r.left, r.right), y - y.coerceIn(r.top, r.bottom))
            if (d < bestDist) {
                bestDist = d
                best = w
            }
        }
        return best
    }

    private fun findHighlightAt(x: Float, y: Float): HighlightItem? {
        for (hl in highlights.asReversed()) {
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
        currentBitmap?.let(::computePageRect)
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
            val sameLine = canJoinHighlightRects(current, next)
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
