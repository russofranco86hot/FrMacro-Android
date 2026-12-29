package com.russofranco.frmacro.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Retoques rápidos de una captura: recortar, tapar datos, señalar y dibujar. El original no se toca. */
class EditActivity : Activity() {
    private var editor: Editor? = null
    private var saving = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val bitmap = try {
            contentResolver.openInputStream(intent.data!!)!!.use { BitmapFactory.decodeStream(it) } ?: throw IOException("formato no válido")
        } catch (e: Exception) { toast("No se pudo abrir la imagen: ${e.message}"); return finish() }
        val view = Editor(this, bitmap).also { editor = it }
        val tools = mutableListOf<TextView>()
        fun choose(tool: Tool) {
            view.tool = tool
            tools.forEachIndexed { i, b ->
                val on = Tool.entries[i] == tool
                b.background = shape(if (on) Colors.accent else Colors.field, dp(12))
                b.setTextColor(if (on) Colors.background else Colors.text)
            }
        }
        Tool.entries.forEach { tool -> tools += button(tool.label) { choose(tool) }.apply { textSize = 13f; setPadding(0, paddingTop, 0, paddingBottom) } }
        choose(Tool.HIDE)
        page(column(10).apply {
            put(buttons(*tools.toTypedArray()), 0)
            put(label("Dibuja con un dedo · mueve y amplía con dos", 12f, Colors.dim).apply { gravity = android.view.Gravity.CENTER }, 6)
        }, view, column(10).apply {
            put(buttons(button("Cancelar") { finish() }, button("↶ Deshacer") { view.undo() }, button("Enviar") { save(true) }, button("Guardar", Colors.green) { save(false) })
                .apply { for (i in 0 until childCount) (getChildAt(i) as TextView).apply { textSize = 13f; setPadding(0, paddingTop, 0, paddingBottom) } }, 0)
        })
    }

    private fun save(share: Boolean) {
        if (saving) return
        saving = true
        val result = editor!!.result()
        Thread {
            val saved = try { store(result) } catch (e: Exception) { null }
            runOnUiThread {
                saving = false
                if (saved == null) toast("No se pudo guardar")
                else {
                    if (share) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, saved)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = android.content.ClipData.newRawUri(null, saved) }, "Enviar"))
                    else toast("Guardada en Imágenes/FrMacro")
                    finish()
                }
            }
        }.start()
    }

    private fun store(bitmap: Bitmap): Uri {
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Editada_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FrMacro")
        }) ?: throw IOException("sin acceso a la galería")
        contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return uri
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    enum class Tool(val label: String) { HIDE("■ Tapar"), BOX("▢ Marco"), ARROW("↗ Flecha"), PEN("✎ Lápiz"), CROP("✂ Recortar") }

    private class Mark(val tool: Tool, val points: MutableList<PointF>, val width: Float) {
        fun rect() = RectF(minOf(points.first().x, points.last().x), minOf(points.first().y, points.last().y), maxOf(points.first().x, points.last().x), maxOf(points.first().y, points.last().y))
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class Editor(context: Context, private val image: Bitmap) : View(context) {
        var tool = Tool.HIDE
        private val marks = ArrayList<Mark>()
        private var current: Mark? = null
        private var scale = 0f
        private var dx = 0f
        private var dy = 0f
        private var moving = false
        private var lastX = 0f
        private var lastY = 0f
        private val zoom = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val before = scale
                scale = (scale * d.scaleFactor).coerceIn(fit() * .8f, 8f)
                dx = d.focusX - (d.focusX - dx) * scale / before
                dy = d.focusY - (d.focusY - dy) * scale / before
                return true
            }
        })

        // Una captura larga supera el tamaño que admite la tarjeta gráfica
        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }

        private fun fit() = minOf(width / image.width.toFloat(), height / image.height.toFloat())

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            // Las muy altas se abren a lo ancho para que se puedan leer
            scale = if (image.height > image.width * 3) w * .9f / image.width else fit()
            dx = (w - image.width * scale) / 2
            dy = maxOf(0f, (h - image.height * scale) / 2)
        }

        fun undo() { marks.removeLastOrNull(); invalidate() }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            zoom.onTouchEvent(e)
            val x = (0 until e.pointerCount).map { e.getX(it) }.average().toFloat()
            val y = (0 until e.pointerCount).map { e.getY(it) }.average().toFloat()
            val at = PointF((e.x - dx) / scale, (e.y - dy) / scale)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { moving = false; current = Mark(tool, mutableListOf(at, at), context.dp(4) / scale) }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { moving = true; current = null; lastX = Float.NaN }
                MotionEvent.ACTION_MOVE -> if (moving) {
                    if (!lastX.isNaN() && e.pointerCount > 1) { dx += x - lastX; dy += y - lastY }
                    lastX = x; lastY = y
                } else current?.let { if (it.tool == Tool.PEN) it.points += at else it.points[1] = at }
                MotionEvent.ACTION_UP -> { current?.let { if (it.rect().run { width() + height() } * scale > context.dp(10)) marks += it }; current = null }
                MotionEvent.ACTION_CANCEL -> current = null
            }
            invalidate()
            return true
        }

        private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 45, 70); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val solid = Paint().apply { color = Color.BLACK }

        private fun draw(canvas: Canvas, mark: Mark) {
            red.strokeWidth = mark.width
            val a = mark.points.first(); val b = mark.points.last()
            when (mark.tool) {
                Tool.HIDE -> canvas.drawRect(mark.rect(), solid) // Opaco: un difuminado se puede llegar a leer
                Tool.BOX -> canvas.drawRect(mark.rect(), red)
                Tool.PEN -> canvas.drawPath(Path().apply { moveTo(a.x, a.y); mark.points.forEach { lineTo(it.x, it.y) } }, red)
                Tool.ARROW -> {
                    val angle = atan2(b.y - a.y, b.x - a.x)
                    val size = minOf(mark.width * 6, hypot(b.x - a.x, b.y - a.y) / 2)
                    canvas.drawLine(a.x, a.y, b.x, b.y, red)
                    for (side in listOf(-.5f, .5f)) canvas.drawLine(b.x, b.y, b.x - size * cos(angle + side), b.y - size * sin(angle + side), red)
                }
                Tool.CROP -> Unit
            }
        }

        private fun crop(): RectF? = (current?.takeIf { it.tool == Tool.CROP } ?: marks.lastOrNull { it.tool == Tool.CROP })?.rect()
            ?.takeIf { it.intersect(0f, 0f, image.width.toFloat(), image.height.toFloat()) && it.width() >= 1 && it.height() >= 1 }

        override fun onDraw(canvas: Canvas) {
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            canvas.clipRect(0f, 0f, image.width.toFloat(), image.height.toFloat())
            canvas.drawBitmap(image, 0f, 0f, null)
            (marks + listOfNotNull(current)).forEach { draw(canvas, it) }
            crop()?.let { canvas.clipOutRect(it); canvas.drawColor(Color.argb(170, 0, 0, 0)) }
        }

        fun result(): Bitmap {
            val area = crop() ?: RectF(0f, 0f, image.width.toFloat(), image.height.toFloat())
            val out = Bitmap.createBitmap(area.width().toInt(), area.height().toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.translate(-area.left.toInt().toFloat(), -area.top.toInt().toFloat())
            canvas.drawBitmap(image, 0f, 0f, null)
            marks.forEach { draw(canvas, it) }
            return out
        }
    }
}

/** Pantalla invisible que abren los accesos directos: lanza la macro y desaparece. */
class RunActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val service = com.russofranco.frmacro.service.FrService.instance
        val id = intent.getStringExtra("id")
        finish()
        if (service == null || id == null) {
            Toast.makeText(this, "Activa primero FrMacro en Accesibilidad", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
        } else android.os.Handler(mainLooper).postDelayed({ service.runner.toggle(id) }, 500)
    }
}
