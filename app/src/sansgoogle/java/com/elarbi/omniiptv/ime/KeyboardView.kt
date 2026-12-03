package com.elarbi.omniiptv.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View

/**
 * Clavier dessiné (léger) : se pilote au doigt ou à la télécommande (une touche en surbrillance,
 * déplacée par les flèches). Les touches sont placées sur 12 colonnes.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(ctx: Context, private val onKey: (Key) -> Unit) : View(ctx) {
    var rows: List<List<Key>> = emptyList()
        set(v) {
            field = v
            selRow = selRow.coerceIn(0, (v.size - 1).coerceAtLeast(0))
            selCol = selCol.coerceIn(0, ((v.getOrNull(selRow)?.size ?: 1) - 1).coerceAtLeast(0))
            requestLayout(); invalidate()
        }
    var upper = false
        set(v) { field = v; invalidate() }
    var shiftOn = false
        set(v) { field = v; invalidate() }
    /** Surbrillance visible (télécommande) ; cachée quand on tape au doigt. */
    var showSel = true
        set(v) { field = v; invalidate() }

    var selRow = 1
        private set
    var selCol = 0
        private set

    private val d = resources.displayMetrics.density
    private val tv = resources.configuration.smallestScreenWidthDp >= 480 || !ctx.packageManager.hasSystemFeature("android.hardware.touchscreen")
    private val keyH = (if (tv) 50 else 46) * d
    private val gap = 4 * d
    private val pad = 6 * d

    private val bg = Paint().apply { color = Color.parseColor("#161A24") }
    private val keyP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2F3547") }
    private val specP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#414A61") }
    private val selP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFB020") }
    private val onP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3E7BFA") }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (rows.size * keyH + pad * 2).toInt()
        setMeasuredDimension(w, h)
    }

    /** Rectangle d'une touche. */
    private fun bounds(r: Int, c: Int, out: RectF) {
        val unit = (width - pad * 2) / 12f
        var x = pad
        val row = rows[r]
        for (i in 0 until c) x += row[i].w * unit
        val top = pad + r * keyH
        out.set(x + gap / 2, top + gap / 2, x + row[c].w * unit - gap / 2, top + keyH - gap / 2)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val radius = 6 * d
        for (r in rows.indices) for (c in rows[r].indices) {
            val k = rows[r][c]
            bounds(r, c, rect)
            val sel = showSel && r == selRow && c == selCol
            val paint = when {
                sel -> selP
                k.code == Key.SHIFT && shiftOn -> onP
                k.special || k.out.length > 1 -> specP
                else -> keyP
            }
            canvas.drawRoundRect(rect, radius, radius, paint)
            val label = if (upper && !k.special) k.label.uppercase() else k.label
            txt.color = if (sel) Color.parseColor("#151515") else Color.WHITE
            txt.textSize = when {
                k.code == Key.SPACE -> keyH * 0.32f
                k.special || label.length > 2 -> keyH * 0.34f
                else -> keyH * 0.46f
            }
            val y = rect.centerY() - (txt.descent() + txt.ascent()) / 2
            canvas.drawText(label, rect.centerX(), y, txt)
        }
    }

    // ---------------- Télécommande ----------------
    fun move(dRow: Int, dCol: Int) {
        if (rows.isEmpty()) return
        showSel = true
        if (dCol != 0) {
            val n = rows[selRow].size
            selCol = ((selCol + dCol) % n + n) % n
        } else if (dRow != 0) {
            val target = (selRow + dRow).coerceIn(0, rows.size - 1)
            if (target != selRow) {
                bounds(selRow, selCol, rect)
                val cx = rect.centerX()
                var best = 0
                var bestD = Float.MAX_VALUE
                for (c in rows[target].indices) {
                    bounds(target, c, rect)
                    val dist = kotlin.math.abs(rect.centerX() - cx)
                    if (dist < bestD) { bestD = dist; best = c }
                }
                selRow = target; selCol = best
            }
        }
        invalidate()
    }

    fun selected(): Key? = rows.getOrNull(selRow)?.getOrNull(selCol)

    /** Place la surbrillance sur la première lettre (ouverture du clavier). */
    fun home() { selRow = 1.coerceAtMost(rows.size - 1); selCol = 0; invalidate() }

    // ---------------- Doigt ----------------
    private val rpt = Handler(Looper.getMainLooper())
    private var held: Key? = null
    private val repeater = object : Runnable {
        override fun run() { held?.let { onKey(it); rpt.postDelayed(this, 70) } }
    }

    private fun keyAt(x: Float, y: Float): Pair<Int, Int>? {
        for (r in rows.indices) for (c in rows[r].indices) {
            bounds(r, c, rect)
            if (rect.contains(x, y)) return r to c
        }
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val rc = keyAt(e.x, e.y) ?: return true
                selRow = rc.first; selCol = rc.second
                showSel = true
                val k = rows[rc.first][rc.second]
                if (k.repeat) { held = k; onKey(k); rpt.postDelayed(repeater, 400) }
            }
            MotionEvent.ACTION_UP -> {
                rpt.removeCallbacks(repeater)
                val wasHeld = held != null
                held = null
                val rc = keyAt(e.x, e.y)
                if (!wasHeld && rc != null && rc.first == selRow && rc.second == selCol) onKey(rows[rc.first][rc.second])
                showSel = false
            }
            MotionEvent.ACTION_CANCEL -> { rpt.removeCallbacks(repeater); held = null; showSel = false }
        }
        return true
    }
}
