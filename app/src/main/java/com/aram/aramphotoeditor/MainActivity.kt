package com.aram.aramphotoeditor

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min

// استوديو آرام — محرر صور حقيقي: فلاتر وقص ورسم وحفظ، من الغوست
class MainActivity : Activity() {
    private val bg = Color.parseColor("#07070B")
    private val surface = Color.parseColor("#12121A")
    private val card = Color.parseColor("#171722")
    private val accent = Color.parseColor("#C9A227")
    private val accent2 = Color.parseColor("#8E2A6E")
    private val textMain = Color.parseColor("#F2EAD8")
    private val muted = Color.parseColor("#A79E8C")
    private lateinit var cairo: Typeface
    private lateinit var cairoReg: Typeface
    private lateinit var body: LinearLayout
    private var panel = 0
    private var current: Bitmap? = null
    private var original: Bitmap? = null
    private val undoStack = mutableListOf<Bitmap>()
    private var brightness = 0f
    private var contrast = 1f
    private var saturation = 1f
    private var brushColor = Color.parseColor("#C9A227")
    private var brushSize = 14f
    private var drawMode = false
    private var savedUri: Uri? = null
    private lateinit var canvasView: DrawView

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()
    private fun prefs() = getSharedPreferences("editor", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cairo = try {
            Typeface.createFromAsset(assets, "fonts/cairo_bold.ttf")
        } catch (e: Exception) { Typeface.DEFAULT_BOLD }
        cairoReg = try {
            Typeface.createFromAsset(assets, "fonts/cairo_regular.ttf")
        } catch (e: Exception) { cairo }
        brushColor = prefs().getInt("brush", brushColor)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(toolBar())
        setContentView(root)
        render()
    }

    override fun onBackPressed() {
        if (panel != 0) { panel = 0; render() }
        else super.onBackPressed()
    }

    private fun cardBg(fill: Int, radius: Int = 20): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), accent)
        }

    private fun heroBg(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(surface, card, accent2)).apply {
        cornerRadius = dp(24).toFloat()
        setStroke(dp(1), accent)
    }

    private fun tv(text: String, size: Float, color: Int = textMain,
                   bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = if (bold) cairo else cairoReg
            setPadding(0, dp(2), 0, dp(2))
        }

    private fun btn(label: String, primary: Boolean = false,
                    onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 15f
        typeface = cairo
        isAllCaps = false
        setTextColor(if (primary) bg else accent)
        background = if (primary) GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(accent, accent2)).apply {
            cornerRadius = dp(16).toFloat()
        } else cardBg(surface, 16)
        elevation = dp(6).toFloat()
        minHeight = dp(48)
        setOnClickListener { onClick() }
    }

    private fun chipRow(labels: List<Pair<String, () -> Unit>>) {
        var row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for ((i, pair) in labels.withIndex()) {
            if (i > 0 && i % 3 == 0) {
                body.addView(row)
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
            }
            val b = btn(pair.first, false, pair.second)
            b.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6); bottomMargin = dp(8) }
            row.addView(b)
        }
        body.addView(row)
    }

    private fun toolBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(surface)
            elevation = dp(8).toFloat()
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val tools = listOf("🎨 فلاتر", "☀ تعديل", "✎ رسم", "✂ قص")
        for ((i, label) in tools.withIndex()) {
            val b = btn(label, panel == i) { panel = i; render() }
            b.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6) }
            bar.addView(b)
        }
        return bar
    }

    inner class DrawView : View(this@MainActivity) {
        val strokes = mutableListOf<Triple<Path, Int, Float>>()
        private var live: Path? = null
        init {
            layoutParams = LinearLayout.LayoutParams(-1, dp(340))
            background = cardBg(surface, 16)
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = current
            if (bmp == null) {
                val p = Paint().apply {
                    color = muted; textSize = dp(16).toFloat()
                    typeface = cairoReg; textAlign = Paint.Align.CENTER
                }
                canvas.drawText("اختر صورة لبدء التحرير",
                    width / 2f, height / 2f, p)
                return
            }
            val scale = min(width.toFloat() / bmp.width,
                height.toFloat() / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = (width - dw) / 2f
            val top = (height - dh) / 2f
            val paint = Paint().apply { isFilterBitmap = true }
            paint.colorFilter = ColorMatrixColorFilter(adjustMatrix())
            canvas.drawBitmap(bmp, null,
                android.graphics.RectF(left, top, left + dw, top + dh),
                paint)
            val sp = Paint().apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                isAntiAlias = true
            }
            for ((path, color, size) in strokes) {
                sp.color = color; sp.strokeWidth = size
                canvas.drawPath(path, sp)
            }
            val lp = live
            if (lp != null) {
                sp.color = brushColor; sp.strokeWidth = brushSize
                canvas.drawPath(lp, sp)
            }
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!drawMode || current == null) return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    live = Path().apply { moveTo(event.x, event.y) }
                }
                MotionEvent.ACTION_MOVE -> live?.lineTo(event.x, event.y)
                MotionEvent.ACTION_UP -> {
                    val p = live
                    if (p != null) strokes.add(
                        Triple(p, brushColor, brushSize))
                    live = null
                }
            }
            invalidate()
            return true
        }
    }

    private fun adjustMatrix(): ColorMatrix {
        val m = ColorMatrix()
        m.setSaturation(saturation)
        val t = (1f - contrast) * 127.5f + brightness
        val cm = ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, t,
            0f, contrast, 0f, 0f, t,
            0f, 0f, contrast, 0f, t,
            0f, 0f, 0f, 1f, 0f))
        m.postConcat(cm)
        return m
    }

    private fun pushUndo() {
        val cur = current ?: return
        undoStack.add(cur.copy(Bitmap.Config.ARGB_8888, false))
        while (undoStack.size > 10) undoStack.removeAt(0)
    }

    private fun applyMatrix(matrix: ColorMatrix, label: String) {
        val cur = current
        if (cur == null) { toast("اختر صورة أولاً"); return }
        pushUndo()
        val out = Bitmap.createBitmap(cur.width, cur.height,
            Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(cur, 0f, 0f, paint)
        current = out
        toast("طُبّق فلتر $label")
        render()
    }

    private fun filterMatrix(name: String): ColorMatrix {
        val m = ColorMatrix()
        when (name) {
            "gray" -> m.setSaturation(0f)
            "sepia" -> m.set(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f))
            "invert" -> m.set(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f))
            "warm" -> m.set(floatArrayOf(
                1.15f, 0f, 0f, 0f, 12f,
                0f, 1.02f, 0f, 0f, 4f,
                0f, 0f, 0.85f, 0f, -12f,
                0f, 0f, 0f, 1f, 0f))
            "cool" -> m.set(floatArrayOf(
                0.85f, 0f, 0f, 0f, -10f,
                0f, 1.0f, 0f, 0f, 2f,
                0f, 0f, 1.18f, 0f, 14f,
                0f, 0f, 0f, 1f, 0f))
            "vivid" -> { m.setSaturation(1.6f) }
        }
        return m
    }

    private fun transform(matrix: Matrix, label: String) {
        val cur = current
        if (cur == null) { toast("اختر صورة أولاً"); return }
        pushUndo()
        current = Bitmap.createBitmap(cur, 0, 0, cur.width,
            cur.height, matrix, true)
        toast(label)
        render()
    }

    private fun cropTo(ratioW: Int, ratioH: Int) {
        val cur = current
        if (cur == null) { toast("اختر صورة أولاً"); return }
        pushUndo()
        val target = ratioW.toFloat() / ratioH.toFloat()
        var w = cur.width
        var h = (w / target).toInt()
        if (h > cur.height) { h = cur.height; w = (h * target).toInt() }
        val x = max(0, (cur.width - w) / 2)
        val y = max(0, (cur.height - h) / 2)
        current = Bitmap.createBitmap(cur, x, y,
            min(w, cur.width - x), min(h, cur.height - y))
        toast("قُصّت الصورة ${ratioW}:${ratioH}")
        render()
    }

    private fun flatten(): Bitmap? {
        val cur = current ?: return null
        val out = Bitmap.createBitmap(cur.width, cur.height,
            Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(adjustMatrix())
        }
        canvas.drawBitmap(cur, 0f, 0f, paint)
        if (canvasView.strokes.isNotEmpty() && canvasView.width > 0) {
            val scale = min(canvasView.width.toFloat() / cur.width,
                canvasView.height.toFloat() / cur.height)
            val left = (canvasView.width - cur.width * scale) / 2f
            val top = (canvasView.height - cur.height * scale) / 2f
            canvas.save()
            canvas.translate(-left / scale, -top / scale)
            canvas.scale(1f / scale, 1f / scale)
            val sp = Paint().apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                isAntiAlias = true
            }
            for ((path, color, size) in canvasView.strokes) {
                sp.color = color; sp.strokeWidth = size
                canvas.drawPath(path, sp)
            }
            canvas.restore()
        }
        return out
    }

    private fun saveToGallery() {
        val bmp = flatten()
        if (bmp == null) { toast("اختر صورة أولاً"); return }
        try {
            val name = "استوديو آرام-" + System.currentTimeMillis() + ".jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        "Pictures/استوديو آرام")
                }
            }
            val uri = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) { toast("تعذر الحفظ"); return }
            val stream = contentResolver.openOutputStream(uri)
            stream?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            savedUri = uri
            toast("حُفظت الصورة في المعرض ✔")
        } catch (e: Exception) {
            toast("تعذر الحفظ: " + (e.message ?: "خطأ"))
        }
    }

    private fun shareSaved() {
        val uri = savedUri
        if (uri == null) { toast("احفظ الصورة أولاً ثم شاركها"); return }
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "مشاركة الصورة"))
        } catch (e: Exception) { toast("لا تطبيق مشاركة متاح") }
    }

    private fun pickImage() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
            }
            startActivityForResult(intent, 41)
        } catch (e: Exception) { toast("لا معرض صور متاح") }
    }

    @Deprecated("framework result")
    override fun onActivityResult(requestCode: Int, resultCode: Int,
                                  data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 41 && resultCode == RESULT_OK) {
            try {
                val stream = data?.data?.let {
                    contentResolver.openInputStream(it) }
                val bmp = stream?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    val maxSide = 1600
                    val scale = min(1f, maxSide.toFloat() /
                        max(bmp.width, bmp.height).toFloat())
                    val sized = if (scale < 1f) Bitmap.createScaledBitmap(
                        bmp, (bmp.width * scale).toInt(),
                        (bmp.height * scale).toInt(), true) else bmp
                    original = sized
                    current = sized.copy(Bitmap.Config.ARGB_8888, true)
                    undoStack.clear()
                    brightness = 0f; contrast = 1f; saturation = 1f
                    savedUri = null
                    toast("فُتحت الصورة، ابدأ التحرير 🎨")
                }
            } catch (e: Exception) { toast("تعذر فتح الصورة") }
            render()
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun slider(label: String, maxV: Int, value: Int,
                       onChange: (Int) -> Unit) {
        body.addView(tv(label, 15f, textMain, true))
        val bar = SeekBar(this).apply {
            max = maxV
            progress = value
            layoutParams = LinearLayout.LayoutParams(-1, dp(44))
            setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?,
                        progress: Int, fromUser: Boolean) {
                        if (fromUser) { onChange(progress)
                            canvasView.invalidate() }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
        }
        body.addView(bar)
    }

    private fun render() {
        body.removeAllViews()
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = heroBg()
            elevation = dp(6).toFloat()
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(14)
            }
        }
        hero.addView(tv("🎨 استوديو آرام", 26f, accent, true))
        hero.addView(tv("محرر صور حقيقي: فلاتر وقص ورسم وحفظ",
            20f, textMain, true))
        val cur = current
        hero.addView(tv(if (cur == null) "لا صورة مفتوحة بعد"
            else "الصورة: ${cur.width}×${cur.height} بكسل",
            13f, muted))
        body.addView(hero)
        canvasView = DrawView()
        body.addView(canvasView)
        chipRow(listOf(
            "🖼 اختيار صورة" to { pickImage() },
            "↩ تراجع" to {
                if (undoStack.isEmpty()) toast("لا خطوة للتراجع")
                else { current = undoStack.removeAt(
                    undoStack.size - 1); render() }
            },
            "⟲ إعادة تعيين" to {
                val orig = original
                if (orig == null) toast("اختر صورة أولاً")
                else { pushUndo()
                    current = orig.copy(Bitmap.Config.ARGB_8888, true)
                    brightness = 0f; contrast = 1f; saturation = 1f
                    canvasView.strokes.clear(); render() }
            }))
        when (panel) {
            0 -> {
                body.addView(tv("قائمة الفلاتر", 17f, accent, true))
                chipRow(listOf(
                    "أبيض وأسود" to {
                        applyMatrix(filterMatrix("gray"), "أبيض وأسود") },
                    "سيبيا" to {
                        applyMatrix(filterMatrix("sepia"), "سيبيا") },
                    "عكس ألوان" to {
                        applyMatrix(filterMatrix("invert"), "عكس") },
                    "دافئ" to {
                        applyMatrix(filterMatrix("warm"), "دافئ") },
                    "بارد" to {
                        applyMatrix(filterMatrix("cool"), "بارد") },
                    "ألوان زاهية" to {
                        applyMatrix(filterMatrix("vivid"), "زاهي") }))
            }
            1 -> {
                body.addView(tv("تعديل حي على الصورة", 17f, accent, true))
                slider("☀ السطوع", 200, (brightness + 100).toInt()) {
                    brightness = it - 100f }
                slider("◐ التباين", 200, (contrast * 100).toInt()) {
                    contrast = it / 100f }
                slider("🌈 التشبع", 200, (saturation * 100).toInt()) {
                    saturation = it / 100f }
                body.addView(btn("تثبيت التعديل على الصورة", true) {
                    applyMatrix(adjustMatrix(), "تعديل")
                    brightness = 0f; contrast = 1f; saturation = 1f
                })
            }
            2 -> {
                body.addView(tv("رسم حر فوق الصورة", 17f, accent, true))
                body.addView(btn(
                    if (drawMode) "✎ الرسم مفعّل — المس الصورة"
                    else "✎ تفعيل الرسم", drawMode) {
                    drawMode = !drawMode; render() })
                val colors = listOf(
                    "ذهبي" to Color.parseColor("#C9A227"),
                    "أحمر" to Color.parseColor("#E53935"),
                    "أبيض" to Color.WHITE,
                    "أسود" to Color.BLACK,
                    "أزرق" to Color.parseColor("#1E88E5"),
                    "أخضر" to Color.parseColor("#43A047"))
                chipRow(colors.map { (label, color) ->
                    label to {
                        brushColor = color
                        prefs().edit().putInt("brush", color).apply()
                        drawMode = true; render()
                    }
                })
                slider("حجم الفرشاة", 60, brushSize.toInt()) {
                    brushSize = max(2, it).toFloat() }
                body.addView(btn("مسح الرسم") {
                    canvasView.strokes.clear()
                    canvasView.invalidate()
                })
            }
            else -> {
                body.addView(tv("قص وتدوير وقلب", 17f, accent, true))
                chipRow(listOf(
                    "✂ قص مربع" to { cropTo(1, 1) },
                    "✂ قص 4:3" to { cropTo(4, 3) },
                    "✂ قص 16:9" to { cropTo(16, 9) },
                    "⟳ تدوير 90°" to {
                        transform(Matrix().apply { postRotate(90f) },
                            "دُوّرت الصورة") },
                    "⇋ قلب أفقي" to {
                        transform(Matrix().apply {
                            postScale(-1f, 1f) }, "قُلبت الصورة") },
                    "⇅ قلب عمودي" to {
                        transform(Matrix().apply {
                            postScale(1f, -1f) }, "قُلبت الصورة") }))
            }
        }
        chipRow(listOf(
            "💾 حفظ في المعرض" to { saveToGallery() },
            "↗ مشاركة" to { shareSaved() },
            "✦ حول" to {
                AlertDialog.Builder(this)
                    .setTitle("استوديو آرام")
                    .setMessage("محرر صور كامل على جهازك: " +
                        "اختيار صورة من المعرض وعرضها على قماش تحرير • فلاتر حقيقية: أبيض وأسود وسيبيا وعكس ألوان ودافئ وبارد • سطوع وتباين وتشبع بمنزلقات حية على البكسلات • قص مربع ونسبة 4:3 وتدوير وقلب أفقي • رسم حر فوق الصورة بألوان وحجم فرشاة • تراجع عن آخر خطوة وإعادة تعيين • حفظ النتيجة في معرض الهاتف ومشاركتها\nالمطور: Aram Aoyal")
                    .setPositiveButton("حسناً", null)
                    .show()
            }))
    }
}
