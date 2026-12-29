package com.russofranco.frmacro.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.russofranco.frmacro.R
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.ImageMatch
import com.russofranco.frmacro.core.Kind
import com.russofranco.frmacro.core.Macro
import com.russofranco.frmacro.core.Step
import com.russofranco.frmacro.ui.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot

/** Botón flotante, paneles, selectores, modo copiar y grabadora. */
class Overlays(private val service: FrService) {
    private val main = Handler(Looper.getMainLooper())
    private val manager get() = service.windowManager
    private val windows = LinkedHashMap<View, LayoutParams>()
    private var bubble: TextView? = null
    private var panel: View? = null
    private var toast: Toast? = null
    private var toastEnd = 0L

    // ---------- Ventanas ----------

    private fun params(width: Int, height: Int, gravity: Int, focusable: Boolean) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_LAYOUT_IN_SCREEN or (if (focusable) 0 else LayoutParams.FLAG_NOT_FOCUSABLE), PixelFormat.TRANSLUCENT,
    ).apply { this.gravity = gravity; title = "FrMacro" }

    private fun show(view: View, params: LayoutParams) { windows[view] = params; manager.addView(view, params); tidy() }
    private fun close(view: View?) { if (view != null && windows.remove(view) != null) { manager.removeView(view); tidy() } }

    // El botón flotante estorba mientras hay otro control en pantalla, salvo para detener
    private fun tidy() { bubble?.visibility = if (windows.size > 1 && !service.runner.busy) View.GONE else View.VISIBLE }

    private fun fullScreen(view: View) = show(view, params(MATCH_PARENT, MATCH_PARENT, Gravity.TOP or Gravity.START, false).apply {
        flags = flags or LayoutParams.FLAG_LAYOUT_NO_LIMITS
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    })

    private fun bar(vararg views: View): View = service.row().apply {
        background = shape(Colors.background, service.dp(18))
        setPadding(service.dp(8), service.dp(8), service.dp(8), service.dp(8))
        views.forEachIndexed { i, v ->
            if (v is TextView) { v.textSize = 14f; v.maxLines = 1; if (v.isClickable) v.setPadding(service.dp(11), v.paddingTop, service.dp(11), v.paddingBottom) }
            addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (i > 0) marginStart = service.dp(5) })
        }
        show(this, params(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, false).apply { y = service.dp(24) })
    }

    fun closeAll() { windows.keys.toList().forEach { close(it) }; bubble = null; panel = null }

    /** Desde el hilo de una macro: quita nuestras ventanas de la imagen mientras se captura. */
    fun <T> hiddenWhile(action: () -> T): T {
        // Un aviso nuestro saldría en la imagen y, al desaparecer, parecería un cambio de página
        val message = onMain { toast.also { it?.cancel(); toast = null } != null && SystemClock.uptimeMillis() < toastEnd }
        if (message) Thread.sleep(500)
        val visible = onMain { windows.keys.any { it.visibility == View.VISIBLE } }
        if (!visible) return action()
        onMain { windows.keys.forEach { it.alpha = 0f } }
        Thread.sleep(60)
        try { return action() } finally { onMain { windows.keys.forEach { it.alpha = 1f } } }
    }

    fun covers(area: Rect): Boolean = onMain {
        windows.any { (view, params) ->
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            params.flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0 && area.left <= at[0] + view.width && area.right >= at[0] &&
                area.top <= at[1] + view.height && area.bottom >= at[1]
        }
    }

    /** Hace que los toques atraviesen nuestras ventanas mientras se ejecuta un gesto. */
    fun letThrough(action: () -> Unit) {
        touchable(false)
        Thread.sleep(60)
        try { action() } finally { touchable(true) }
    }

    private fun touchable(on: Boolean) = onMain {
        windows.forEach { (view, params) ->
            params.flags = if (on) params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
            manager.updateViewLayout(view, params)
        }
    }

    private fun <T> onMain(action: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        val done = CountDownLatch(1)
        var result: Result<T>? = null
        main.post { result = runCatching(action); done.countDown() }
        if (!done.await(5, TimeUnit.SECONDS)) throw IllegalStateException("La pantalla no responde")
        return result!!.getOrThrow()
    }

    fun message(text: String, ms: Long = 2500) {
        main.post {
            toast?.cancel()
            toast = Toast.makeText(service, text, if (ms > 3000) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).also { it.show() }
            toastEnd = SystemClock.uptimeMillis() + 4500
        }
    }

    // ---------- Botón flotante ----------

    fun refresh() {
        val running = service.runner.busy
        if (!Store.bubble && !running) { val old = bubble; bubble = null; close(old); return }
        val view = bubble ?: createBubble().also { bubble = it }
        if (!running) done = 0
        view.text = if (!running) "" else if (done == 0) "■" else "■ $done"
        view.textSize = if (done == 0) 20f else 13f
        view.contentDescription = if (running) "Detener FrMacro" else "Abrir FrMacro"
        val circle = shape(if (running) Colors.red else Color.argb(225, 0, 0, 0), service.dp(24))
        view.background = if (running) circle else LayerDrawable(arrayOf(circle, service.getDrawable(R.drawable.ic_bolt))).apply { service.dp(11).let { setLayerInset(1, it, it, it, it) } }
        view.setTextColor(if (running) Colors.background else Colors.green)
        tidy()
    }

    private var done = 0

    /** Muestra en el botón cuántas capturas van. */
    fun progress(count: Int) { main.post { done = count; if (service.runner.busy) refresh() } }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble(): TextView {
        val size = service.dp(48)
        val view = service.label("", 20f).apply { gravity = Gravity.CENTER }
        val params = params(size, size, Gravity.TOP or Gravity.START, false)
        val screen = service.screen.size
        params.x = Store.bubbleX.coerceIn(0, screen.x - size)
        params.y = Store.bubbleY.coerceIn(0, screen.y - size * 2)
        view.setOnClickListener { if (service.runner.busy) service.runner.stopAll() else openPanel() }
        var stopping = false

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        view.setOnTouchListener { v, e ->
            // Se detiene al apoyar el dedo: los toques de la macro cancelan el nuestro antes de levantarlo
            if (e.action == MotionEvent.ACTION_DOWN) {
                stopping = service.runner.busy
                if (stopping) service.runner.stopAll()
            }
            if (stopping) return@setOnTouchListener true
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(e.rawX - downX, e.rawY - downY) > service.dp(8)) moved = true
                    if (moved) {
                        params.x = startX + (e.rawX - downX).toInt(); params.y = startY + (e.rawY - downY).toInt()
                        manager.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick() else {
                    val now = service.screen.size
                    params.x = if (params.x + size / 2 < now.x / 2) 0 else now.x - size // Se pega al borde
                    params.y = params.y.coerceIn(0, now.y - size * 2)
                    manager.updateViewLayout(v, params)
                    Store.bubbleX = params.x; Store.bubbleY = params.y
                }
            }
            true
        }
        show(view, params)
        return view
    }

    // ---------- Panel ----------

    private fun openPanel(content: LinearLayout.() -> Unit) {
        close(panel)
        val box = service.column(14).apply { background = shape(Colors.background, service.dp(20)); isClickable = true; content() }
        val root = object : FrameLayout(service) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) closePanel(); return true }
                return super.dispatchKeyEvent(event)
            }
        }
        root.setBackgroundColor(Color.argb(110, 0, 0, 0))
        root.setOnClickListener { closePanel() }
        root.addView(ScrollView(service).apply { addView(box) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply {
            val m = service.dp(16); setMargins(m, m * 2, m, m * 2)
        })
        panel = root
        show(root, params(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER, true).apply { softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE })
    }

    private fun closePanel() { close(panel); panel = null }

    private fun item(text: String, action: () -> Unit) = service.button(text, Colors.card) { closePanel(); action() }.apply { textSize = 14f; minHeight = service.dp(58) }

    fun openPanel() = openPanel {
        val runner = service.runner
        fun header(text: String) = put(service.label(text, 13f, Colors.dim, true), 12)
        put(service.row().apply {
            fill(service.label("FrMacro", 19f, Colors.accent, true))
            addView(service.button("✕") { closePanel() })
        }, 0)
        header("CAPTURAR")
        put(service.buttons(
            item("Ventana") { runner.quick("Captura", Step.of("shot", "target" to "window")) },
            item("Región") { pick(Kind.RECT) { rect, _ -> runner.quick("Captura", Step.of("shot", "target" to "region", "rect" to rect)) } },
            item("Pantalla") { runner.quick("Captura", Step.of("shot", "target" to "screen")) }), 6)
        put(service.buttons(
            item("⏬ Scroll automático") { configure("autoscroll", "Scroll automático") },
            item("📜 Captura larga") { configure("longshot", "Captura larga") }))
        header("COPIAR TEXTO")
        put(service.buttons(
            item("Elegir") { copyMode(false) },
            item("De imagen") { copyMode(true) }), 6)
        put(service.buttons(
            item("Todo") { runner.quick("Copiar texto", Step("copy_screen")) },
            item("Hasta el final") { runner.quick("Copiar texto", Step("copy_scroll")) },
            item("QR") { runner.quick("Leer código", Step("read_qr"), Step.of("clip", "text" to "{codigo}"), Step.of("toast", "text" to "{codigo}")) }))
        header("AUTOMATIZAR")
        put(service.buttons(item("👆 Clicker") { clicker() }, item("⏺ Grabar macro") { record() }), 6)
        val macros = Store.macros
        if (macros.isNotEmpty()) {
            val favorites = macros.filter { it.favorite }
            header(if (favorites.isEmpty()) "MIS MACROS" else "FAVORITAS")
            favorites.ifEmpty { macros }.forEach { macro -> put(item("▶  " + macro.name) { runner.quick(macro.name, Step.of("run_macro", "macro" to macro.id)) }.apply { minHeight = service.dp(46) }, 6) }
        }
        put(service.buttons(
            item("Abrir la app") { service.returnToApp() },
            item("Ocultar botón") { Store.bubble = false; refresh(); message("Puedes volver a mostrarlo desde la app o los ajustes rápidos") }), 14)
    }

    // ---------- Desde la app ----------

    /** El usuario elige en la app qué hacer; aquí se le deja ir a la pantalla donde quiere hacerlo. */
    fun later(tool: String) {
        close(laterBar)
        lateinit var view: View
        view = bar(
            service.label("Abre la pantalla que quieras", 14f),
            service.button("Empezar", Colors.green) { close(view); tool(tool) },
            service.button("✕") { close(view) })
        laterBar = view
    }

    private fun tool(name: String) = when (name) {
        "autoscroll" -> configure("autoscroll", "Scroll automático")
        "longshot" -> configure("longshot", "Captura larga")
        "copy" -> copyMode(false)
        "clicker" -> clicker()
        else -> record()
    }

    private var laterBar: View? = null
    private var savedBar: View? = null

    fun saved(uri: Uri, text: String) {
        close(savedBar)
        lateinit var view: View
        fun go(label: String, action: () -> Unit) = service.button(label) { close(view); action() }
        view = bar(
            service.label("✓", 16f, Colors.green, true).apply { contentDescription = text },
            go("Ver") { openSafely(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) },
            go("Editar") { openSafely(Intent(service, EditActivity::class.java).setData(uri)) },
            go("Enviar") { service.shareImage(uri) },
            go("Borrar") { service.contentResolver.delete(uri, null, null); message("Captura borrada") },
            go("✕") {})
        savedBar = view
        view.postDelayed({ close(view) }, 8000)
    }

    private fun openSafely(intent: Intent) = try { service.open(intent) } catch (e: Exception) { message("No hay ninguna app para abrirla") }

    /** Opciones de una captura antes de empezar; se recuerdan para la próxima vez. */
    private fun configure(type: String, title: String, step: Step = Store.quickStep(type)): Unit = openPanel {
        put(service.label(title, 19f, Colors.accent, true), 0)
        put(StepForm(service, step) { kind, done ->
            closePanel()
            pick(kind, false, { configure(type, title, step) }) { value, color -> done(value, color); configure(type, title, step) }
        })
        put(service.buttons(service.button("Cancelar") { closePanel() }, service.button("▶ Empezar", Colors.green) {
            Store.setQuickStep(step)
            closePanel()
            service.runner.quick(title, step)
        }), 16)
    }

    // ---------- Elegir en pantalla ----------

    /** Para el editor: deja ir a otra app antes de marcar. */
    fun pickLater(kind: Kind, color: Boolean, done: (String, String?) -> Unit) {
        lateinit var view: View
        view = bar(
            service.label("Ve a la app y", 14f),
            service.button("◎ Marcar", Colors.accent) {
                close(view)
                val back = { service.returnToApp() }
                pick(kind, color, back) { value, c -> back(); done(value, c) }
            },
            service.button("✕") { close(view); service.returnToApp() })
    }

    private fun pick(kind: Kind, color: Boolean = false, cancelled: () -> Unit = {}, done: (String, String?) -> Unit) {
        lateinit var controls: View
        val picker = Picker(service, kind)
        fun end() { close(picker); close(controls) }
        fullScreen(picker)
        controls = bar(
            service.label(when (kind) { Kind.RECT -> "Arrastra la región"; Kind.IMAGE -> "Rodea el icono"; else -> "Toca el punto" }, 14f),
            service.button("✓", Colors.green) {
                val value = picker.value() ?: return@button
                end()
                if (kind == Kind.IMAGE) return@button cropPicture(value, cancelled) { done(it, null) }
                if (!color) return@button done(value, null)
                val at = picker.point!!
                Thread {
                    Thread.sleep(300)
                    val hex = try {
                        val shot = service.screen.take("screen", null, null)
                        val pixel = shot.bitmap.getPixel(at.x.coerceIn(0, shot.bitmap.width - 1), at.y.coerceIn(0, shot.bitmap.height - 1))
                        shot.bitmap.recycle()
                        "#%06X".format(pixel and 0xFFFFFF)
                    } catch (e: Exception) { Store.log("No se pudo leer el color: ${e.message}"); null }
                    main.post { done(value, hex) }
                }.start()
            },
            service.button("✕") { end(); cancelled() })
    }

    private fun cropPicture(area: String, cancelled: () -> Unit, done: (String) -> Unit) {
        val (x, y, w, h) = area.split(',').map { it.toInt() }
        if (w > 600 || h > 600) { message("Elige una zona más pequeña: sólo el icono", 4000); return cancelled() }
        Thread {
            Thread.sleep(300)
            val text = try {
                val shot = service.screen.take("region", Rect(x, y, x + w, y + h), null)
                if (ImageMatch.isPlain(shot.bitmap.pixels())) throw IllegalArgumentException("Esa zona es de un solo color. Rodea algo con dibujo.")
                encodePicture(shot.bitmap).also { shot.bitmap.recycle() }
            } catch (e: Exception) { message(e.message ?: "No se pudo capturar"); null }
            main.post { if (text == null) cancelled() else done(text) }
        }.start()
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class Picker(context: Context, private val kind: Kind) : View(context) {
        var point: Point? = null
        private var rect: Rect? = null
        private val area = kind == Kind.RECT || kind == Kind.IMAGE
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.accent; style = Paint.Style.STROKE; strokeWidth = context.dp(2).toFloat() }
        private val shade = Paint().apply { color = Color.argb(110, 0, 0, 0) }

        fun value(): String? = if (area) rect?.takeIf { it.width() > 10 && it.height() > 10 }?.let { "${it.left},${it.top},${it.width()},${it.height()}" }
        else point?.let { "${it.x},${it.y}" }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = e.rawX.toInt(); val y = e.rawY.toInt()
            if (!area) point = Point(x, y)
            else if (e.action == MotionEvent.ACTION_DOWN) { point = Point(x, y); rect = null }
            else point?.let { rect = Rect(minOf(it.x, x), minOf(it.y, y), maxOf(it.x, x), maxOf(it.y, y)) }
            invalidate()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val at = IntArray(2).also { getLocationOnScreen(it) }
            canvas.translate(-at[0].toFloat(), -at[1].toFloat())
            canvas.save()
            rect?.let { canvas.clipOutRect(it) }
            canvas.drawPaint(shade)
            canvas.restore()
            rect?.let { canvas.drawRect(it, line) }
            if (!area) point?.let {
                val r = context.dp(18).toFloat()
                canvas.drawCircle(it.x.toFloat(), it.y.toFloat(), r, line)
                canvas.drawLine(it.x - r * 1.6f, it.y.toFloat(), it.x + r * 1.6f, it.y.toFloat(), line)
                canvas.drawLine(it.x.toFloat(), it.y - r * 1.6f, it.x.toFloat(), it.y + r * 1.6f, line)
            }
        }
    }

    // ---------- Copiar texto ----------

    private fun copyMode(ocr: Boolean) {
        message(if (ocr) "Leyendo la imagen…" else "Buscando textos…")
        Thread {
            Thread.sleep(350)
            val items = try { if (ocr) service.texts.recognizeScreen(null) else service.texts.visible() }
            catch (e: Exception) { Store.log("Copiar texto: ${e.message}"); message(e.message ?: "No se pudo leer"); return@Thread }
            main.post { if (items.isEmpty()) message("No se encontró texto" + if (ocr) "" else ". Prueba \"De imagen\"") else showItems(items) }
        }.start()
    }

    private fun showItems(items: List<TextItem>) {
        lateinit var controls: View
        val view = ItemsView(service, items)
        fun end() { close(view); close(controls) }
        fun withText(action: (String) -> Unit) {
            val text = view.selection()
            if (text.isEmpty()) message("Toca los textos que quieras") else { end(); action(text) }
        }
        fullScreen(view)
        controls = bar(
            service.button("Copiar", Colors.accent) { withText { service.copy(it); message("Copiado") } },
            service.button("Todo") { view.toggleAll() },
            service.button("Editar") { withText { editText(it) } },
            service.button("Enviar") { withText { service.share(it) } },
            service.button("✕") { end() })
    }

    private fun editText(initial: String) = openPanel {
        var text = initial
        put(service.label("Editar antes de copiar", 17f, Colors.accent, true), 0)
        put(service.input(initial, type = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) { text = it }.apply { maxLines = 14 })
        put(service.buttons(service.button("Cancelar") { closePanel() },
            service.button("Copiar", Colors.accent) { closePanel(); service.copy(text); message("Copiado") }), 12)
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class ItemsView(context: Context, private val items: List<TextItem>) : View(context) {
        private val selected = LinkedHashSet<TextItem>()
        private var adding = true
        private val border = Paint().apply { color = Colors.accent; style = Paint.Style.STROKE; strokeWidth = context.dp(1).toFloat() }
        private val fill = Paint().apply { color = Color.argb(100, 0, 229, 255) }

        fun selection() = items.filter { it in selected }.joinToString("\n") { it.text }
        fun toggleAll() { if (selected.size == items.size) selected.clear() else selected.addAll(items); invalidate() }

        // Un toque elige un texto; arrastrando se eligen varios
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val item = items.filter { it.bounds.contains(e.rawX.toInt(), e.rawY.toInt()) }.minByOrNull { it.bounds.width() * it.bounds.height() }
            if (e.action == MotionEvent.ACTION_DOWN) adding = item !in selected
            if (item != null && e.action != MotionEvent.ACTION_UP) { if (adding) selected += item else selected -= item; invalidate() }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val at = IntArray(2).also { getLocationOnScreen(it) }
            canvas.drawColor(Color.argb(70, 0, 0, 0))
            canvas.translate(-at[0].toFloat(), -at[1].toFloat())
            for (item in items) { if (item in selected) canvas.drawRect(item.bounds, fill); canvas.drawRect(item.bounds, border) }
        }
    }

    // ---------- Clicker ----------

    private fun clicker() {
        lateinit var controls: View
        val points = PointsView(service)
        fun end() { close(points); close(controls) }
        fullScreen(points)
        controls = bar(
            service.label("Toca los puntos en orden", 14f),
            service.button("↶") { points.undo() },
            service.button("✓", Colors.green) { if (points.points.isNotEmpty()) { end(); clickerOptions(points.points) } },
            service.button("✕") { end() })
    }

    private fun clickerOptions(points: List<Point>) = openPanel {
        val tap = Step("tap")
        var (interval, times, seconds, jitter) = Store.clicker
        fun macro(): Macro {
            val clicks = points.flatMap { listOf(tap.copy().set("at", "${it.x},${it.y}").set("jitter", jitter), Step.of("wait", "ms" to interval)) }
            return Macro(name = "Clicker de ${points.size} " + if (points.size == 1) "punto" else "puntos", actions = (listOf(Step.of("repeat", "times" to times, "seconds" to seconds)) + clicks + Step("endrepeat")).toMutableList())
        }
        fun remember() { Store.clicker = listOf(interval, times, seconds, jitter).map { it.filter(Char::isDigit).ifEmpty { "0" } } }
        fun field(label: String, value: String, set: (String) -> Unit) {
            put(service.label(label, 13f, Colors.dim), 12)
            put(service.input(value, type = android.text.InputType.TYPE_CLASS_NUMBER, onChange = set), 4)
        }
        put(service.label("Clicker", 19f, Colors.accent, true), 0)
        field("Pausa tras cada toque (ms)", interval) { interval = it }
        field("Vueltas (0 = hasta que lo detengas)", times) { times = it }
        field("Parar a los segundos (0 = nunca)", seconds) { seconds = it }
        field("Variación aleatoria (px)", jitter) { jitter = it }
        put(service.buttons(
            service.button("Cancelar") { closePanel() },
            service.button("Guardar") { remember(); closePanel(); macro().let { Store.save(it); message("Guardada como \"${it.name}\"") } },
            service.button("Empezar", Colors.green) { remember(); closePanel(); service.runner.quick("Clicker", *macro().actions.toTypedArray()) }), 16)
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private class PointsView(context: Context) : View(context) {
        val points = ArrayList<Point>()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.accent }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Colors.background; textAlign = Paint.Align.CENTER; textSize = context.dp(15).toFloat(); isFakeBoldText = true }

        fun undo() { points.removeLastOrNull(); invalidate() }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_UP) { points += Point(e.rawX.toInt(), e.rawY.toInt()); invalidate() }
            return true
        }
        override fun onDraw(canvas: Canvas) {
            val at = IntArray(2).also { getLocationOnScreen(it) }
            canvas.drawColor(Color.argb(80, 0, 0, 0))
            canvas.translate(-at[0].toFloat(), -at[1].toFloat())
            points.forEachIndexed { i, p ->
                canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), context.dp(15).toFloat(), fill)
                canvas.drawText("${i + 1}", p.x.toFloat(), p.y - (text.ascent() + text.descent()) / 2, text)
            }
        }
    }

    // ---------- Grabar una macro ----------

    /**
     * Android no deja ver los toques hechos en otras apps. La grabadora los recibe en una capa
     * transparente, los anota y los repite sobre la app para que el usuario siga su camino.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun record() {
        val steps = ArrayList<Step>()
        var last = SystemClock.uptimeMillis()
        lateinit var controls: View
        lateinit var counter: TextView
        val layer = object : View(service) {
            override fun onDraw(canvas: Canvas) {
                val p = Paint().apply { color = Colors.red; style = Paint.Style.STROKE; strokeWidth = service.dp(4).toFloat() }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            }
        }
        fun add(step: Step, startedAt: Long) {
            val pause = startedAt - last
            if (pause > 100) steps += Step.of("wait", "ms" to pause)
            steps += step
            counter.text = "⏺ ${steps.count { it.type != "wait" }}"
        }
        fun perform(step: Step) {
            Thread {
                try {
                    letThrough { play(step) }
                } catch (e: Exception) { Store.log("Grabadora: ${e.message}") }
                last = SystemClock.uptimeMillis()
            }.start()
        }
        val points = ArrayList<Point>()
        layer.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) points.clear()
            for (i in 0 until e.historySize) points += Point(e.getHistoricalX(i).toInt(), e.getHistoricalY(i).toInt())
            points += Point(e.rawX.toInt(), e.rawY.toInt())
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val step = gesture(points.toList(), e.eventTime - e.downTime)
                add(step, e.downTime)
                perform(step)
            }
            true
        }
        fun end() { close(layer); close(controls) }
        fun extra(text: String, step: Step) = service.button(text) { add(step, SystemClock.uptimeMillis()); if (step.type == "key") perform(step) else message("Captura añadida") }
        counter = service.label("⏺ 0", 14f, Colors.red, true)
        fullScreen(layer)
        controls = bar(counter,
            extra("◁", Step.of("key", "key" to "back")),
            extra("○", Step.of("key", "key" to "home")),
            extra("📷", Step.of("shot", "target" to "window")),
            service.button("✓", Colors.green) {
                end()
                if (steps.isNotEmpty()) {
                    // La espera anterior al primer toque no hace falta
                    if (steps.first().type == "wait") steps.removeAt(0)
                    val macro = Macro(name = "Grabada " + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date()), actions = steps)
                    Store.save(macro)
                    message("Guardada como \"${macro.name}\"")
                }
            },
            service.button("✕") { end() })
    }

    private fun play(step: Step) {
        fun point(key: String) = step.text(key).split(',').map { it.toInt() }
        when (step.type) {
            "tap" -> point("at").let { service.screen.tap(it[0], it[1]) }
            "long_press" -> point("at").let { service.screen.tap(it[0], it[1], step.long("ms")) }
            "path" -> service.screen.path(step.text("path").split(' ').map { p -> p.split(',').let { Point(it[0].toInt(), it[1].toInt()) } }, step.long("ms"))
            "key" -> service.performGlobalAction(if (step.text("key") == "back") android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK else android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    private fun gesture(points: List<Point>, ms: Long): Step {
        val first = points.first()
        val limit = service.dp(12)
        if (points.all { abs(it.x - first.x) < limit && abs(it.y - first.y) < limit }) {
            return if (ms < 400) Step.of("tap", "at" to "${first.x},${first.y}") else Step.of("long_press", "at" to "${first.x},${first.y}", "ms" to ms)
        }
        val every = maxOf(1, points.size / 40)
        val kept = points.filterIndexed { i, _ -> i % every == 0 || i == points.lastIndex }.distinct()
        return Step.of("path", "path" to kept.joinToString(" ") { "${it.x},${it.y}" }, "ms" to maxOf(50, ms))
    }
}
