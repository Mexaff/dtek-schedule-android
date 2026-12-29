package dtek.schedule

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.time.LocalDate
import java.time.LocalTime

/** Кольори вікна, як THEMES десктопа; on/off/maybe — клітинки графіка. */
class Pal(val dark: Boolean) {
    private val m = (if (dark) mapOf(
        "fg" to "#e6e6e6", "muted" to "#a0a0a0", "empty" to "#8a8a8a",
        "chart_bg" to "#2b2b2b", "grid" to "#4a4a4a", "border" to "#3a3a3a", "gap" to "#1e2125", "gap_on" to "#b4b4b4", // у темній — ледь помітні межі
        "on" to "#dcdcdc", "off" to "#101418", "maybe" to "#ffca28",
        "red" to "#ef5350", "green" to "#66bb6a", "orange" to "#ffa726", "blue" to "#64b5f6", "marker" to "#ff1744",
        "warn" to "#ffa726",
    ) else mapOf(
        "fg" to "#212121", "muted" to "#555555", "empty" to "#777777",
        "chart_bg" to "#fafafa", "grid" to "#bdbdbd", "border" to "#9e9e9e", "gap" to "#fafafa", "gap_on" to "#fafafa",
        "on" to "#ffffff", "off" to "#37474f", "maybe" to "#ffca28",
        "red" to "#b71c1c", "green" to "#2e7d32", "orange" to "#e65100", "blue" to "#1565c0", "marker" to "#ff1744",
        "warn" to "#8a6100", // жовто-коричневий «увага», щоб не плутати з червоним
    )).mapValues { Color.parseColor(it.value) }

    operator fun get(key: String) = m.getValue(key)
}

/** Графік на сьогодні й завтра по півгодинах (вигляд як таблиця на сайті ДТЕК), позначка поточного часу і легенда.
 *  Кожен день: рядок з датою, під ним таблиця на всю ширину; шкала годин — над першою таблицею, поточний час — під нею. */
class ChartView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    var state: State? = null
        set(v) { field = v; requestLayout(); invalidate() }
    var pal = Pal(false)

    private val k = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pad = 4 * k // відступ таблиці від країв
    private val cellW = 36 * k // година; таблиця ширша за екран і прокручується (ChartView лежить у HorizontalScrollView)
    private val dateH = 26 * k
    private val rowH = 52 * k
    private val markH = 42 * k // під першою таблицею — стрілка і підпис поточного часу
    private val gapH = 10 * k // між днями
    private val legendLine = 26 * k
    private val legend = listOf("on" to "світло є", "off" to "світла немає", "maybe" to "можливе вимкнення")

    /** Висота шкали з повернутими на 90° підписами «00-01» … «23-24»; заодно задає їхній шрифт. */
    private fun headerH(): Float {
        paint.textSize = 14 * sp
        paint.typeface = Typeface.DEFAULT
        return paint.measureText("00-01") + 8 * k
    }

    /** Висота блоку дня: дата; у першого — шкала і смуга часу; таблиця — якщо графік опубліковано. */
    private fun blockH(i: Int, row: Map<String, String>?): Float =
        dateH + (if (row != null) rowH + (if (i == 0) headerH() + markH else gapH) else gapH)

    private fun days() = state?.let { shownDays(it, LocalDate.now()) } ?: emptyList()

    /** Видима частина (вікно прокрутки) і на скільки прокручено: дата й легенда малюються в ній — не «їдуть». */
    private fun viewW() = (parent as? View)?.width?.takeIf { it > 0 }?.toFloat()
        ?: (resources.displayMetrics.widthPixels - 32 * k)
    private fun scrollX0() = ((parent as? View)?.scrollX ?: 0).toFloat()

    /** X червоної лінії поточного часу — щоб вікно прокрутки могло поставити її по центру. */
    fun nowX(): Float = LocalTime.now().let { pad + (it.hour + it.minute / 60f) * cellW }

    /** Позиції пунктів легенди з переносом на новий рядок, якщо не вміщаються: (x, номер рядка). */
    private fun legendLayout(w: Float): List<Pair<Float, Int>> {
        paint.textSize = 12 * sp
        paint.typeface = Typeface.DEFAULT
        var x = pad
        var line = 0
        return legend.map { (_, label) ->
            val itemW = 26 * k + paint.measureText(label)
            if (x > pad && x + itemW > w) { x = pad; line++ }
            (x to line).also { x += itemW + 16 * k }
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = (2 * pad + 24 * cellW).toInt()
        val days = days()
        val h = if (days.isEmpty()) 0f else days.withIndex().sumOf { (i, d) -> blockH(i, d.second).toDouble() }.toFloat() +
            (legendLayout(viewW()).last().second + 1) * legendLine
        setMeasuredDimension(w, h.toInt())
    }

    /** Блискавка зі значка програми; crossed — перекреслена («світла немає»). bg — колір під значком (проміжок біля риски). */
    private fun bolt(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, bg: Int, crossed: Boolean) {
        val s = size / 48f // у полі 64×64 блискавка займає 28×48 з центром (32, 32)
        val path = Path()
        listOf(36 to 8, 18 to 36, 31 to 36, 26 to 56, 46 to 26, 33 to 26).forEachIndexed { i, (px, py) ->
            val x = cx + (px - 32) * s
            val y = cy + (py - 32) * s
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawPath(path, paint)
        if (!crossed) return
        val dx = size * 0.3f // риска не ширша за саму блискавку — вміщається у вузьку клітинку
        val dy = size * 0.45f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = bg
        paint.strokeWidth = size * 0.2f
        c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, paint)
        paint.color = color
        paint.strokeWidth = size * 0.08f
        c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    override fun onDraw(c: Canvas) {
        if (state == null) return
        val w = width.toFloat()
        c.drawColor(pal["chart_bg"])
        val cell = cellW
        val sx = scrollX0() + pad // лівий край видимої частини
        var y = 0f
        for ((i, d) in days().withIndex()) {
            val (day, row) = d
            // дата (і «графік ще не опубліковано», якщо таблиці немає)
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.LEFT
            paint.color = pal["fg"]
            paint.textSize = 14 * sp
            paint.typeface = Typeface.DEFAULT_BOLD
            val base = y + dateH / 2 + paint.textSize / 3
            c.drawText(day.take(5), sx, base, paint)
            if (row == null) {
                val x = sx + paint.measureText(day.take(5)) + 10 * k
                paint.color = pal["empty"]
                paint.textSize = 13 * sp
                paint.typeface = Typeface.DEFAULT
                c.drawText("графік ще не опубліковано", x, base, paint)
                y += blockH(i, row)
                continue
            }
            var rowTop = y + dateH
            if (i == 0) { // шкала «00-01» … «23-24», повернута на 90° (читається знизу вгору), як на сайті ДТЕК
                rowTop += headerH()
                paint.color = pal["fg"]
                for (h in 0 until 24) {
                    val label = "${h.toString().padStart(2, '0')}-${(h + 1).toString().padStart(2, '0')}"
                    val x = pad + h * cell + cell / 2 + paint.textSize * 0.35f
                    c.save()
                    c.rotate(-90f, x, rowTop - 4 * k)
                    c.drawText(label, x, rowTop - 4 * k, paint)
                    c.restore()
                }
            }
            drawRow(c, row, rowTop, cell)
            if (i == 0) drawNow(c, rowTop, cell, w)
            y += blockH(i, row)
        }
        drawLegend(c, y, sx)
    }

    private fun drawRow(c: Canvas, row: Map<String, String>, top: Float, cell: Float) {
        paint.style = Paint.Style.FILL
        var from = 0 // однакові півгодини — одним прямокутником, без шва між половинами години
        for (slot in 1..48) {
            if (slot < 48 && slotState(row, slot) == slotState(row, from)) continue
            paint.color = pal[slotState(row, from)]
            c.drawRect(pad + from * cell / 2, top, pad + slot * cell / 2, top + rowH, paint)
            from = slot
        }
        val icon = minOf(cell * 1.4f, rowH * 0.5f) // ширина блискавки — 0,58 від розміру
        for (h in 0 until 24) { // значок — на годинах, цілком без світла або з можливим вимкненням
            val a = slotState(row, 2 * h)
            if (a == "on" || a != slotState(row, 2 * h + 1)) continue
            bolt(c, pad + h * cell + cell / 2, top + rowH / 2, icon, if (a == "off") pal["on"] else pal["off"], pal[a], a == "off")
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * k // проміжки між годинами: між світлими клітинками — трохи темніші за них
        for (h in 1 until 24) {
            paint.color = pal[if (slotState(row, 2 * h - 1) == "on" && slotState(row, 2 * h) == "on") "gap_on" else "gap"]
            c.drawLine(pad + h * cell, top, pad + h * cell, top + rowH, paint)
        }
        paint.color = pal["border"]
        paint.strokeWidth = k
        c.drawRect(pad, top, pad + 24 * cell, top + rowH, paint)
    }

    /** Поточний час: червона лінія через таблицю, стрілка під нею і підпис часу. */
    private fun drawNow(c: Canvas, top: Float, cell: Float, w: Float) {
        val now = LocalTime.now()
        val x = pad + (now.hour + now.minute / 60f) * cell
        val bottom = top + rowH
        val boxTop = bottom + 12 * k
        paint.style = Paint.Style.FILL
        paint.color = pal["marker"]
        paint.strokeWidth = 3 * k
        c.drawLine(x, top - 3 * k, x, boxTop, paint)
        c.drawPath(Path().apply { // стрілка вістрям угору під таблицею
            moveTo(x, bottom - 2 * k); lineTo(x + 8 * k, bottom + 11 * k); lineTo(x - 8 * k, bottom + 11 * k); close()
        }, paint)
        val lx = x.coerceIn(28 * k, w - 28 * k)
        c.drawRect(lx - 28 * k, boxTop, lx + 28 * k, boxTop + 24 * k, paint)
        paint.color = Color.WHITE
        paint.textSize = 14 * sp
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        c.drawText(now.format(HM), lx, boxTop + 12 * k + paint.textSize / 3, paint)
    }

    private fun drawLegend(c: Canvas, top: Float, sx: Float) {
        val sq = 20 * k
        for ((i, p) in legendLayout(viewW()).withIndex()) {
            val (state, label) = legend[i]
            val pos = (sx - pad + p.first) to p.second // у видимій частині
            val ly = top + pos.second * legendLine
            paint.style = Paint.Style.FILL
            paint.color = pal[state]
            c.drawRect(pos.first, ly, pos.first + sq, ly + sq, paint)
            if (state != "on") bolt(c, pos.first + sq / 2, ly + sq / 2, sq * 0.7f,
                if (state == "off") pal["on"] else pal["off"], pal[state], state == "off")
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = k
            paint.color = pal["border"]
            c.drawRect(pos.first, ly, pos.first + sq, ly + sq, paint)
            paint.style = Paint.Style.FILL
            paint.color = pal["fg"]
            paint.textAlign = Paint.Align.LEFT
            paint.textSize = 12 * sp
            paint.typeface = Typeface.DEFAULT
            c.drawText(label, pos.first + sq + 6 * k, ly + sq / 2 + paint.textSize / 3, paint)
        }
    }
}
