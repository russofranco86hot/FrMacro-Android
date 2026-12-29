package com.russofranco.frmacro.service

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.russofranco.frmacro.R
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Los recortes que buscan las macros se guardan en ellas mismas (PNG en base64): así también se exportan. */
fun encodePicture(bitmap: Bitmap): String = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().let { Base64.encodeToString(it, Base64.NO_WRAP) }
fun decodePicture(text: String): Bitmap? = try { Base64.decode(text, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) } } catch (e: IllegalArgumentException) { null }

fun Bitmap.pixels() = Pixels(width, height, IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) })

/** Lo que hace cada acción y cómo se comprueba cada condición del [Catalog]. */
class Device(private val service: FrService) : Host {
    private val screen get() = service.screen
    private val texts get() = service.texts
    private val audio get() = service.getSystemService(AudioManager::class.java)

    @Volatile private var torchOn = false
    private var speech: TextToSpeech? = null
    @Volatile private var speechOk = false

    override fun findMacro(id: String): Macro? = Store.macros.firstOrNull { it.id == id }
    override fun log(text: String) = Store.log(text)
    override fun setVariable(name: String, value: String) = Store.setVariable(name.trim().trim('{', '}'), value)

    override fun getVariable(name: String, run: Run): String? = run.data[name] ?: when (name) {
        "fecha" -> now("yyyy-MM-dd")
        "hora" -> now("HH:mm:ss")
        "bateria" -> battery().toString()
        "app" -> service.triggers.currentApp
        "macro" -> run.macro.name
        else -> Store.variable(name)
    }

    private fun now(pattern: String) = SimpleDateFormat(pattern, Locale.US).format(Date())

    // ---------- Acciones ----------

    override fun execute(step: Step, run: Run) {
        when (step.type) {
            "tap" -> {
                val at = point(step, "at")
                val jitter = step.int("jitter").coerceAtLeast(0)
                val times = step.long("times").coerceAtLeast(1)
                for (i in 1..times) {
                    run.check()
                    screen.tap(at.x + Random.nextInt(-jitter, jitter + 1), at.y + Random.nextInt(-jitter, jitter + 1))
                    if (i < times) run.sleep(step.long("gap"))
                }
            }
            "long_press" -> point(step, "at").let { screen.tap(it.x, it.y, step.long("ms")) }
            "swipe" -> { val a = point(step, "from"); val b = point(step, "to"); screen.swipe(a.x, a.y, b.x, b.y, step.long("ms")) }
            "path" -> screen.path(step.text("path").trim().split(Regex("\\s+")).map { parsePoint(it) }, step.long("ms"))
            "pinch" -> point(step, "at").let { screen.pinch(it.x, it.y, step.int("size"), step.text("dir") == "in") }
            "tap_text" -> tapText(step, run)
            "tap_image" -> {
                val found = waitUntil(run, step.long("timeout")) { findImage(step, run) }
                if (!found) throw IOException("no se encontró la imagen")
                parsePoint(Store.variable("imagen")!!).let { screen.tap(it.x, it.y) }
            }
            "input" -> input(step)
            "scroll" -> advance(step, screen.appBounds(), false)
            "key" -> global(step.text("key"))

            "shot" -> screen.save(screen.take(step.text("target"), rect(step), run).bitmap, "Captura_" + stamp(), null, saved = offer(run, "Captura guardada"))
            "autoscroll" -> autoScroll(step, run)
            "longshot" -> longShot(step, run)

            "copy_screen" -> deliver(step, (if (step.text("source") == "ocr") texts.recognizeScreen(null) else texts.visible()).joinToString("\n") { it.text })
            "copy_scroll" -> copyScroll(step, run)
            "read_region" -> setVariable(step.text("var"), texts.recognizeScreen(requireNotNull(rect(step)) { "Falta elegir la región" }).joinToString("\n") { it.text })
            "read_qr" -> texts.codes().let { codes ->
                setVariable(step.text("var"), codes.joinToString("\n"))
                if (codes.isEmpty()) log("${run.macro.name}: no se encontró ningún código")
            }
            "clip" -> copy(step.text("text"))

            "open_app" -> open(service.packageManager.getLaunchIntentForPackage(step.text("app")) ?: throw IOException("La app ${step.text("app")} no está instalada"))
            "open_url" -> open(Intent(Intent.ACTION_VIEW, Uri.parse(step.text("url").trim())))
            "share" -> share(step.text("text"))
            "http" -> http(step)

            "toast" -> service.overlays.message(step.text("text"))
            "notify" -> notify(step.text("title"), step.text("text"))
            "speak" -> speak(step.text("text"))
            "vibrate" -> (if (Build.VERSION.SDK_INT >= 31) service.getSystemService(VibratorManager::class.java).defaultVibrator else service.getSystemService(Vibrator::class.java))
                .vibrate(VibrationEffect.createOneShot(step.long("ms").coerceIn(1, 10000), VibrationEffect.DEFAULT_AMPLITUDE))
            "torch" -> torch(step.text("mode"))
            "volume" -> {
                val stream = when (step.text("stream")) { "ring" -> AudioManager.STREAM_RING; "alarm" -> AudioManager.STREAM_ALARM; else -> AudioManager.STREAM_MUSIC }
                audio.setStreamVolume(stream, audio.getStreamMaxVolume(stream) * step.int("level").coerceIn(0, 100) / 100, 0)
            }
            "brightness" -> {
                if (!Settings.System.canWrite(service)) {
                    open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + service.packageName)))
                    throw IOException("Falta el permiso para modificar los ajustes del sistema")
                }
                Settings.System.putInt(service.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                Settings.System.putInt(service.contentResolver, Settings.System.SCREEN_BRIGHTNESS, step.int("level").coerceIn(1, 100) * 255 / 100)
            }
            "media" -> {
                val key = when (step.text("key")) {
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "stop" -> KeyEvent.KEYCODE_MEDIA_STOP; else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
            "ringer" -> audio.ringerMode = if (step.text("mode") == "vibrate") AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL

            "set" -> setVariable(step.text("var"), when (step.text("mode")) {
                "calc" -> Expressions.calculate(step.text("value"))
                "random" -> minOf(step.long("min"), step.long("max")).let { low -> Random.nextLong(low, maxOf(step.long("min"), step.long("max")) + 1).toString() }
                else -> step.text("value")
            })
            "extract" -> {
                val match = Regex(step.text("regex")).find(step.text("text"))
                setVariable(step.text("var"), match?.let { it.groupValues.getOrNull(1) ?: it.value } ?: "")
            }
            "write" -> writeFile(step.text("file"), step.text("text") + "\n", step.bool("append"))
            "log" -> log(step.text("text"))

            "wait" -> run.sleep(step.long("ms") + step.long("random").let { if (it > 0) Random.nextLong(it + 1) else 0 })
            "wait_for" -> {
                val condition = step.condition() ?: return
                val met = waitUntil(run, step.long("timeout")) { check(condition, run) != step.bool("not") }
                setVariable("cumplido", if (met) "si" else "no")
            }
            "enable_macro" -> findMacro(step.text("macro"))?.let {
                Store.setEnabled(it.id, when (step.text("mode")) { "on" -> true; "off" -> false; else -> !it.enabled })
            }
            else -> throw IOException("Acción desconocida: ${step.type}")
        }
    }

    private fun waitUntil(run: Run, timeout: Long, test: () -> Boolean): Boolean {
        val end = System.nanoTime() + timeout * 1_000_000
        while (true) {
            run.check()
            if (test()) return true
            if (System.nanoTime() >= end) return false
            run.sleep(250)
        }
    }

    private fun parsePoint(text: String): Point {
        val parts = text.split(',')
        require(parts.size == 2) { "Punto no válido: \"$text\"" }
        return Point(parts[0].trim().toDouble().toInt(), parts[1].trim().toDouble().toInt())
    }

    private fun point(step: Step, key: String): Point {
        require(step.text(key).isNotBlank()) { "Falta elegir el punto" }
        return parsePoint(step.text(key))
    }

    private fun rect(step: Step): Rect? {
        val parts = step.text("rect").split(',').mapNotNull { it.trim().toIntOrNull() }
        return if (parts.size == 4 && parts[2] > 0 && parts[3] > 0) Rect(parts[0], parts[1], parts[0] + parts[2], parts[1] + parts[3]) else null
    }

    private fun tapText(step: Step, run: Run) {
        var item: TextItem? = null
        val found = waitUntil(run, step.long("timeout")) {
            item = texts.find(step.text("text"), step.bool("exact"), step.bool("ocr"))
            item != null
        }
        if (!found) throw IOException("no se encontró \"${step.text("text")}\"")
        var node = item!!.node
        while (node != null && !node.isClickable) node = node.parent
        if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) screen.tap(item!!.bounds.centerX(), item!!.bounds.centerY())
    }

    private fun input(step: Step) {
        val field = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: throw IOException("no hay ningún campo de texto seleccionado")
        val before = if (step.bool("append") && !field.isShowingHintText) field.text?.toString().orEmpty() else ""
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, before + step.text("text")) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) throw IOException("este campo no admite escritura")
    }

    private fun global(key: String) {
        val action = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "power" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "split" -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            else -> if (Build.VERSION.SDK_INT >= 31) AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else AccessibilityService.GLOBAL_ACTION_BACK
        }
        if (!service.performGlobalAction(action)) throw IOException("Android no permitió el botón")
    }

    // ---------- Scroll y capturas ----------

    /** @param precise para unir imágenes: sin inercia */
    private fun advance(step: Step, area: Rect, precise: Boolean) {
        val zone = Rect(area).apply { intersect(screen.usable()) }
        val part = step.int("percent").coerceIn(5, 90) / 200.0
        val x = zone.centerX()
        val y = zone.centerY()
        val dy = (zone.height() * part).toInt()
        val dx = (zone.width() * maxOf(part, 0.35)).toInt()
        when (step.text("method")) {
            "right" -> screen.swipe(x + dx, y, x - dx, y, 220)
            "left" -> screen.swipe(x - dx, y, x + dx, y, 220)
            "up" -> screen.swipe(x, y - dy, x, y + dy, 450, true)
            "tap" -> point(step, "at").let { screen.tap(it.x, it.y) }
            "edge" -> screen.tap(zone.left + zone.width() * 92 / 100, y)
            "node" -> texts.scrollable()?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            else -> screen.swipe(x, y + dy, x, y - dy, if (precise) 600 else 450, true)
        }
    }

    private inner class Capturer(private val step: Step, private val run: Run, private val precise: Boolean) : ScrollLoop.Screen<Shot> {
        private val target = step.text("target")
        private val rect = rect(step)
        private val app = screen.appWindow()?.root?.packageName
        private val area = if (target == "region") requireNotNull(rect) { "Falta elegir la región" } else screen.appBounds()

        override fun grab(): ScrollLoop.Frame<Shot> {
            run.check()
            val shot = screen.take(target, rect, run)
            return ScrollLoop.Frame(screen.rows(shot), shot)
        }
        override fun discard(frame: ScrollLoop.Frame<Shot>) = frame.image.bitmap.recycle()
        override fun advance() = try {
            advance(step, area, precise)
        } catch (e: IOException) {
            run.sleep(400) // Un toque casual del usuario interrumpe el gesto: se vuelve a intentar
        }
        override fun sleep(ms: Long) = run.sleep(ms)
        override fun sameApp(): Boolean = screen.appWindow()?.root?.packageName.let { it == null || it == app }
    }

    private fun autoScroll(step: Step, run: Run) {
        val folder = "Scroll_" + stamp()
        val pdf = if (step.bool("pdf")) PdfFile(service, "$folder.pdf") else null
        val (end, count) = try {
            ScrollLoop.run(Capturer(step, run, false), step.long("delay"), step.bool("end"), step.int("max")) { frame, number ->
                setVariable("capturas", number.toString())
                service.overlays.progress(number)
                screen.save(frame.image.bitmap, "$folder-%04d".format(number), folder, pdf)
                true
            }
        } catch (e: StoppedException) {
            finished("Detenido: capturas en Imágenes/FrMacro/$folder")
            throw e
        } finally {
            pdf?.let { screen.finish(it) }
        }
        finished(when (end) {
            ScrollEnd.END -> "Final: $count capturas en Imágenes/FrMacro/$folder"
            ScrollEnd.NEVER_MOVED -> "La pantalla no se movió. Prueba otro tipo de movimiento."
            ScrollEnd.APP_CHANGED -> "Detenido al cambiar de app: $count capturas"
            else -> "Máximo alcanzado: $count capturas"
        })
    }

    private fun longShot(step: Step, run: Run) {
        val stitcher = ImageStitcher()
        var doubtful = 0
        var full = false
        try {
            ScrollLoop.run(Capturer(step, run, true), step.long("delay"), true, step.int("max")) { frame, number ->
                service.overlays.progress(number)
                val result = stitcher.add(frame.rows)
                frame.image.bitmap.recycle()
                if (result == Stitch.GUESSED) doubtful++
                full = result == Stitch.FULL
                !full && doubtful < 3
            }
        } finally {
            // También al detenerla: se guarda lo reunido hasta el momento
            if (stitcher.rows.isNotEmpty()) {
                val rows = stitcher.rows
                val bitmap = Bitmap.createBitmap(rows[0].size, rows.size, Bitmap.Config.ARGB_8888)
                rows.forEachIndexed { y, row -> bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1) }
                val name = "Larga_" + stamp()
                val pdf = if (step.bool("pdf")) PdfFile(service, "$name.pdf") else null
                screen.save(bitmap, name, null, pdf, offer(run, "Captura larga guardada"))
                pdf?.let { screen.finish(it) }
                finished("Captura larga de ${rows.size} px guardada" + when {
                    full -> " (tamaño máximo alcanzado)"
                    doubtful > 0 -> " (revisa la unión)"
                    else -> ""
                })
            }
        }
    }

    /** Tras una captura hecha a mano ofrece verla, editarla o enviarla. En las macros no molesta. */
    private fun offer(run: Run, text: String): ((Uri) -> Unit)? = if (run.macro.id == Runner.QUICK) ({ uri -> service.overlays.saved(uri, text) }) else null

    private fun findImage(step: Step, run: Run): Boolean {
        val wanted = picture(step.text("image"))
        val shot = screen.take("screen", null, run)
        val hit = try { ImageMatch.find(shot.bitmap.pixels(), wanted, step.int("similarity").coerceIn(1, 100)) } finally { shot.bitmap.recycle() }
        if (hit != null) setVariable("imagen", "${hit.x + wanted.width / 2},${hit.y + wanted.height / 2}")
        return hit != null
    }

    private var lastPicture: Pair<String, Pixels>? = null

    @Synchronized private fun picture(text: String): Pixels {
        require(text.isNotEmpty()) { "Falta elegir la imagen" }
        lastPicture?.let { if (it.first == text) return it.second }
        val bitmap = requireNotNull(decodePicture(text)) { "La imagen guardada no es válida" }
        return bitmap.pixels().also { lastPicture = text to it; bitmap.recycle() }
    }

    private fun finished(text: String) { log(text); service.overlays.message(text, 4000) }
    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    // ---------- Texto ----------

    private fun copyScroll(step: Step, run: Run) {
        val all = mutableListOf<String>()
        val move = Step.of("scroll", "method" to "down", "percent" to 60)
        var empty = 0
        var page = texts.visible().map { it.text }
        TextTools.merge(all, page)
        for (i in 1..step.int("max").coerceAtLeast(1)) {
            advance(move, screen.appBounds(), true)
            run.sleep(step.long("delay"))
            val next = texts.visible().map { it.text }
            if (TextTools.merge(all, next, page) > 0) empty = 0 else if (++empty >= 2) break
            page = next
        }
        deliver(step, all.joinToString("\n"))
    }

    private fun deliver(step: Step, text: String) {
        if (text.isEmpty()) throw IOException("no se encontró texto")
        when (step.text("to")) {
            "var" -> setVariable(step.text("var"), text)
            "file" -> writeFile(step.text("file"), text + "\n", true)
            else -> { copy(text); service.overlays.message("Copiado: ${text.length} caracteres") }
        }
    }

    fun copy(text: String) =
        service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FrMacro", text))

    fun share(text: String) = open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Compartir"))

    fun shareImage(uri: Uri) = open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }, "Enviar"))

    fun open(intent: Intent) = service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun writeFile(name: String, text: String, append: Boolean) {
        val folder = Environment.DIRECTORY_DOCUMENTS + "/FrMacro/"
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val existing = service.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(folder, name), null)
            ?.use { if (it.moveToFirst()) ContentUris.withAppendedId(files, it.getLong(0)) else null }
        val uri = existing ?: service.contentResolver.insert(files, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        }) ?: throw IOException("no se pudo crear $name")
        service.contentResolver.openOutputStream(uri, if (append) "wa" else "wt")!!.use { it.write(text.toByteArray()) }
    }

    // ---------- Red y dispositivo ----------

    private fun http(step: Step) {
        val connection = URL(step.text("url").trim()).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = step.text("method")
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            for (line in step.text("headers").lines()) {
                if (':' in line) connection.setRequestProperty(line.substringBefore(':').trim(), line.substringAfter(':').trim())
            }
            if (step.text("method") in setOf("POST", "PUT")) {
                connection.doOutput = true
                connection.outputStream.use { it.write(step.text("body").toByteArray()) }
            }
            val code = connection.responseCode
            val body = (if (code >= 400) connection.errorStream else connection.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            setVariable("http_estado", code.toString())
            setVariable(step.text("var"), if (step.text("path").isBlank() || code >= 400) body else Expressions.json(body, step.text("path").trim()))
        } finally {
            connection.disconnect()
        }
    }

    private fun notify(title: String, text: String) {
        val manager = service.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("macros", "Avisos de macros", NotificationManager.IMPORTANCE_DEFAULT))
        if (!manager.areNotificationsEnabled()) throw IOException("Falta el permiso de notificaciones")
        val open = PendingIntent.getActivity(service, 0, service.appIntent(), PendingIntent.FLAG_IMMUTABLE)
        manager.notify((System.currentTimeMillis() % 100000).toInt(), Notification.Builder(service, "macros").setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }

    @Synchronized private fun speak(text: String) {
        if (speech == null) {
            val ready = CountDownLatch(1)
            speech = TextToSpeech(service) { status -> speechOk = status == TextToSpeech.SUCCESS; ready.countDown() }
            ready.await(8, TimeUnit.SECONDS)
        }
        if (!speechOk) { speech = null; throw IOException("No hay voz instalada en el móvil") }
        speech!!.speak(text, TextToSpeech.QUEUE_ADD, null, "frmacro")
    }

    private fun torch(mode: String) {
        val cameras = service.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: throw IOException("Este móvil no tiene linterna")
        val on = when (mode) { "on" -> true; "off" -> false; else -> !torchOn }
        cameras.setTorchMode(id, on)
        torchOn = on
    }

    fun battery(): Int = service.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    fun release() { speech?.shutdown() }

    // ---------- Condiciones ----------

    override fun check(condition: Step, run: Run): Boolean = when (condition.type) {
        "c_compare" -> Expressions.compare(condition.text("left"), condition.text("op"), condition.text("right"))
        "c_text" -> texts.find(condition.text("text"), false, condition.bool("ocr")) != null
        "c_image" -> findImage(condition, run)
        "c_app" -> service.triggers.currentApp == condition.text("app")
        "c_time" -> Schedule.inRange(condition.text("from"), condition.text("to"), condition.text("days"), LocalDateTime.now())
        "c_battery" -> Expressions.compare(battery().toString(), condition.text("op"), condition.text("level"))
        "c_charging" -> service.getSystemService(BatteryManager::class.java).isCharging
        "c_wifi" -> service.triggers.wifi
        "c_screen" -> service.getSystemService(PowerManager::class.java).isInteractive
        "c_unlocked" -> !service.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        "c_headset" -> service.triggers.headset()
        "c_pixel" -> pixel(condition, run)
        else -> { log("Condición desconocida: ${condition.type}"); false }
    }

    private fun pixel(condition: Step, run: Run): Boolean {
        val at = point(condition, "at")
        val wanted = Color.parseColor(condition.text("color").trim())
        val shot = screen.take("screen", null, run)
        val color = shot.bitmap.getPixel(at.x.coerceIn(0, shot.bitmap.width - 1), at.y.coerceIn(0, shot.bitmap.height - 1))
        shot.bitmap.recycle()
        val tolerance = condition.int("tolerance")
        return Math.abs(Color.red(color) - Color.red(wanted)) <= tolerance &&
            Math.abs(Color.green(color) - Color.green(wanted)) <= tolerance &&
            Math.abs(Color.blue(color) - Color.blue(wanted)) <= tolerance
    }
}
