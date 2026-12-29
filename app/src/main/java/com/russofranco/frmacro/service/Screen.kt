package com.russofranco.frmacro.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.russofranco.frmacro.Store
import com.russofranco.frmacro.core.PdfWriter
import com.russofranco.frmacro.core.Rows
import com.russofranco.frmacro.core.Run
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** PDF en Documentos/FrMacro al que se van añadiendo capturas. Se usa sólo desde el hilo que guarda. */
class PdfFile(private val service: FrService, val name: String) {
    private val resolver = service.contentResolver
    private val uri: Uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/FrMacro/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("no se pudo crear el PDF")
    private val out = resolver.openOutputStream(uri)!!.buffered()
    private val writer = PdfWriter(out)
    val pages get() = writer.pages

    /** Las imágenes muy altas se reparten en páginas con la proporción de un A4. */
    fun add(bitmap: Bitmap) {
        val most = if (bitmap.height > bitmap.width * 3) bitmap.width * PdfWriter.PAGE_HEIGHT / PdfWriter.PAGE_WIDTH else bitmap.height
        for (top in 0 until bitmap.height step most) {
            val height = minOf(most, bitmap.height - top)
            val part = if (height == bitmap.height) bitmap else Bitmap.createBitmap(bitmap, 0, top, bitmap.width, height)
            val jpeg = ByteArrayOutputStream()
            part.compress(Bitmap.CompressFormat.JPEG, 88, jpeg)
            if (part !== bitmap) part.recycle()
            writer.page(jpeg.toByteArray(), bitmap.width, height)
        }
    }

    fun finish() {
        try {
            if (pages > 0) writer.finish()
        } finally { out.close() }
        if (pages > 0) resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        else resolver.delete(uri, null, null)
    }
}

/** Una captura y su posición en la pantalla. */
class Shot(val bitmap: Bitmap, val left: Int, val top: Int)

/** Capturas y gestos. Salvo que se indique, los métodos bloquean: no llamar desde el hilo principal. */
class Screen(private val service: FrService) {
    private val main = Handler(Looper.getMainLooper())
    private val saver = Executors.newSingleThreadExecutor()
    private val pending = Semaphore(3) // Límite de imágenes en memoria a la espera de guardarse

    val size: Point get() = service.windowManager.currentWindowMetrics.bounds.let { Point(it.width(), it.height()) }

    /** Zona útil: la pantalla sin las barras del sistema. */
    fun usable(): Rect {
        val metrics = service.windowManager.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val b = metrics.bounds
        return Rect(b.left + bars.left, b.top + bars.top, b.right - bars.right, b.bottom - bars.bottom)
    }

    fun appWindow(): AccessibilityWindowInfo? {
        val apps = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return apps.firstOrNull { it.isActive } ?: apps.firstOrNull { it.isFocused } ?: apps.firstOrNull()
    }

    fun appBounds(): Rect = Rect().also { r -> appWindow()?.getBoundsInScreen(r) }.takeIf { !it.isEmpty } ?: usable()

    // ---------- Capturar ----------

    /** @param target "window", "screen" o "region" (con [rect]) */
    fun take(target: String, rect: Rect?, run: Run?): Shot {
        val window = appWindow()
        val bounds = Rect().also { window?.getBoundsInScreen(it) }
        val wantsWindow = target == "window" || (target == "region" && rect != null && bounds.contains(rect))

        val full = if (Build.VERSION.SDK_INT >= 34 && window != null && wantsWindow) {
            // Sólo la app: el botón flotante y los avisos no salen
            Shot(retry(run) { service.takeScreenshotOfWindow(window.id, service.mainExecutor, it) }, bounds.left, bounds.top)
        } else {
            service.overlays.hiddenWhile {
                Shot(retry(run) { service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, it) }, 0, 0)
            }
        }
        return when {
            target == "region" -> crop(full, requireNotNull(rect) { "Falta elegir la región" })
            target == "window" && full.bitmap.width == size.x && full.left == 0 && Build.VERSION.SDK_INT < 34 -> crop(full, Rect(usable()).apply { if (!bounds.isEmpty) intersect(bounds) })
            else -> full
        }
    }

    private fun crop(shot: Shot, rect: Rect): Shot {
        val local = Rect(rect).apply { offset(-shot.left, -shot.top) }
        if (!local.intersect(0, 0, shot.bitmap.width, shot.bitmap.height)) throw IOException("La región está fuera de la pantalla")
        if (local.width() == shot.bitmap.width && local.height() == shot.bitmap.height) return shot
        val cropped = Bitmap.createBitmap(shot.bitmap, local.left, local.top, local.width(), local.height())
        shot.bitmap.recycle()
        return Shot(cropped, local.left + shot.left, local.top + shot.top)
    }

    private fun retry(run: Run?, request: (AccessibilityService.TakeScreenshotCallback) -> Unit): Bitmap {
        for (attempt in 0 until 15) {
            run?.check()
            val future = CompletableFuture<Any>()
            main.post {
                try {
                    request(object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) { future.complete(result) }
                        override fun onFailure(errorCode: Int) { future.complete(errorCode) }
                    })
                } catch (e: Exception) { future.completeExceptionally(e) }
            }
            val result = try { future.get(8, TimeUnit.SECONDS) } catch (e: TimeoutException) { throw IOException("Android no respondió a la captura") }
            if (result is AccessibilityService.ScreenshotResult) {
                result.hardwareBuffer.use { buffer ->
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: throw IOException("Captura vacía")
                    return hardware.copy(Bitmap.Config.ARGB_8888, true).also { hardware.recycle() }
                }
            }
            when (result) {
                // Android limita la frecuencia de las capturas
                AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> Thread.sleep(120)
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> throw IOException("Esta app no permite capturas de pantalla")
                AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> throw IOException("Desactiva y vuelve a activar FrMacro en Accesibilidad")
                else -> if (attempt >= 3) throw IOException("No se pudo capturar (error $result)") else Thread.sleep(200)
            }
        }
        throw IOException("Android está limitando las capturas")
    }

    /** Píxeles de la captura sin las barras del sistema (el reloj cambia solo). */
    fun rows(shot: Shot): Rows {
        val usable = usable()
        val area = Rect(0, 0, shot.bitmap.width, shot.bitmap.height)
        area.intersect(usable.left - shot.left, usable.top - shot.top, usable.right - shot.left, usable.bottom - shot.top)
        return Array(area.height()) { y ->
            IntArray(area.width()).also { shot.bitmap.getPixels(it, 0, area.width(), area.left, area.top + y, area.width(), 1) }
        }
    }

    // ---------- Guardar ----------

    /**
     * Guarda en segundo plano en Imágenes/FrMacro y libera la imagen.
     * @param pdf añade la imagen también a este PDF
     * @param saved se llama en el hilo principal con la imagen ya guardada
     */
    fun save(bitmap: Bitmap, name: String, folder: String?, pdf: PdfFile? = null, saved: ((Uri) -> Unit)? = null) {
        pending.acquire()
        saver.execute {
            try {
                val uri = write(bitmap, name, folder)
                pdf?.add(bitmap)
                if (saved != null) main.post { saved(uri) }
            } catch (e: Exception) {
                Store.log("No se pudo guardar $name: ${e.message}")
            } finally {
                bitmap.recycle()
                pending.release()
            }
        }
    }

    /** Cierra el PDF cuando se hayan guardado todas sus imágenes. */
    fun finish(pdf: PdfFile) = saver.execute {
        try { pdf.finish(); Store.log("PDF de ${pdf.pages} páginas en Documentos/FrMacro/${pdf.name}") }
        catch (e: Exception) { Store.log("No se pudo guardar el PDF: ${e.message}") }
    }

    private fun write(bitmap: Bitmap, name: String, folder: String?): Uri {
        // JPEG no admite más de 65535 px de alto
        val jpeg = Store.jpeg && bitmap.height < 65000
        val resolver = service.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name + if (jpeg) ".jpg" else ".png")
            put(MediaStore.Images.Media.MIME_TYPE, if (jpeg) "image/jpeg" else "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FrMacro" + if (folder == null) "" else "/$folder")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri: Uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("sin acceso a la galería")
        try {
            resolver.openOutputStream(uri).use { out ->
                val ok = out != null && bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 92, out)
                if (!ok) throw IOException("error al escribir")
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    // ---------- Gestos ----------

    fun tap(x: Int, y: Int, ms: Long = 40) = stroke(line(x, y, x, y), ms)

    /**
     * @param hold termina casi parado para que la página no siga por inercia y se salte contenido.
     * Quedarse quieto no basta: Android 17 calcula la velocidad con los últimos movimientos recibidos.
     */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long, hold: Boolean = false) {
        val path = line(x1, y1, x2, y2)
        if (!hold) return stroke(path, ms)
        val first = StrokeDescription(path, 0, ms, true)
        dispatch(GestureDescription.Builder().addStroke(first).build(), ms)
        val slow = line(x2, y2, x2 + (x2 - x1).coerceIn(-SLOW_PIXELS, SLOW_PIXELS), y2 + (y2 - y1).coerceIn(-SLOW_PIXELS, SLOW_PIXELS))
        dispatch(GestureDescription.Builder().addStroke(first.continueStroke(slow, 0, 300, false)).build(), 300)
    }

    fun path(points: List<Point>, ms: Long) {
        require(points.isNotEmpty()) { "El gesto no tiene puntos" }
        stroke(Path().apply {
            moveTo(points[0].x.toFloat(), points[0].y.toFloat())
            points.drop(1).ifEmpty { points }.forEach { lineTo(it.x.toFloat(), it.y.toFloat()) }
        }, ms)
    }

    fun pinch(x: Int, y: Int, size: Int, zoomIn: Boolean) {
        val near = 40
        val far = near + size / 2
        val (from, to) = if (zoomIn) near to far else far to near
        dispatch(GestureDescription.Builder()
            .addStroke(StrokeDescription(line(x - from, y, x - to, y), 0, 400))
            .addStroke(StrokeDescription(line(x + from, y, x + to, y), 0, 400)).build(), 400)
    }

    private fun line(x1: Int, y1: Int, x2: Int, y2: Int) = Path().apply {
        moveTo(maxOf(0, x1).toFloat(), maxOf(0, y1).toFloat())
        lineTo(maxOf(0, x2).toFloat(), maxOf(0, y2).toFloat())
    }

    private fun stroke(path: Path, ms: Long) {
        val time = ms.coerceIn(1, GestureDescription.getMaxGestureDuration())
        dispatch(GestureDescription.Builder().addStroke(StrokeDescription(path, 0, time)).build(), time)
    }

    private fun dispatch(gesture: GestureDescription, ms: Long) {
        val area = RectF()
        val touched = (0 until gesture.strokeCount).any { i ->
            gesture.getStroke(i).path.computeBounds(area, true)
            service.overlays.covers(Rect().also { area.roundOut(it) })
        }
        if (touched) service.overlays.letThrough { inject(gesture, ms) } else inject(gesture, ms)
    }

    private fun inject(gesture: GestureDescription, ms: Long) {
        val future = CompletableFuture<Boolean>()
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) { future.complete(true) }
            override fun onCancelled(description: GestureDescription?) { future.complete(false) }
        }, main)
        if (!accepted) throw IOException("Android rechazó el gesto")
        val done = try { future.get(ms + 5000, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) { false }
        if (!done) throw IOException("Gesto interrumpido (¿tocaste la pantalla?)")
    }

    private companion object { const val SLOW_PIXELS = 6 }
}

val android.content.Context.windowManager: WindowManager get() = getSystemService(WindowManager::class.java)
