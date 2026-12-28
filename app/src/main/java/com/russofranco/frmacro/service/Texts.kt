package com.russofranco.frmacro.service

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

class TextItem(val text: String, val bounds: Rect, val node: AccessibilityNodeInfo? = null)

/** Lectura del texto de la pantalla: de los elementos de la app o de la imagen. */
class Texts(private val service: FrService) {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val barcodes by lazy { BarcodeScanning.getClient() }

    /** Textos visibles de la app en uso, de arriba abajo. */
    fun visible(): List<TextItem> {
        val items = ArrayList<TextItem>()
        val root = service.screen.appWindow()?.root ?: service.rootInActiveWindow ?: return items
        collect(root, items, 0)
        return items.sortedWith(compareBy({ it.bounds.top / 12 }, { it.bounds.left }))
    }

    /** Busca también en diálogos, teclado y barra de notificaciones, pero no en lo que dibuja FrMacro. */
    private fun everywhere(): List<TextItem> {
        val items = ArrayList<TextItem>()
        for (window in service.windows) {
            if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            window.root?.let { collect(it, items, 0) }
        }
        return items
    }

    private fun collect(node: AccessibilityNodeInfo, items: MutableList<TextItem>, depth: Int) {
        if (depth > 60 || items.size > 3000 || !node.isVisibleToUser) return
        val text = (node.text?.takeIf { it.isNotBlank() } ?: node.contentDescription)?.toString()?.trim()
        if (!text.isNullOrEmpty() && !node.isPassword) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            // Muchas apps repiten en el contenedor la descripción de lo que contiene
            if (!bounds.isEmpty && items.none { it.text == text && Rect.intersects(it.bounds, bounds) }) items += TextItem(text, bounds, node)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, items, depth + 1) }
    }

    fun find(text: String, exact: Boolean, ocr: Boolean): TextItem? {
        if (text.isBlank()) return null
        fun best(items: List<TextItem>) = items.firstOrNull { it.text.equals(text, true) }
            ?: if (exact) null else items.filter { it.text.contains(text, true) }.minByOrNull { it.text.length }
        return best(everywhere()) ?: if (ocr) best(recognizeScreen(null)) else null
    }

    fun recognizeScreen(rect: Rect?): List<TextItem> {
        val shot = service.screen.take(if (rect == null) "window" else "region", rect, null)
        try {
            return recognize(shot.bitmap).onEach { it.bounds.offset(shot.left, shot.top) }
        } finally {
            shot.bitmap.recycle()
        }
    }

    private fun recognize(bitmap: Bitmap): List<TextItem> {
        val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 30, TimeUnit.SECONDS)
        return result.textBlocks.flatMap { it.lines }.map { TextItem(it.text, Rect(it.boundingBox ?: Rect())) }
    }

    fun codes(): List<String> {
        val shot = service.screen.take("window", null, null)
        try {
            return Tasks.await(barcodes.process(InputImage.fromBitmap(shot.bitmap, 0)), 30, TimeUnit.SECONDS).mapNotNull { it.rawValue }
        } finally {
            shot.bitmap.recycle()
        }
    }

    /** Elemento desplazable más grande de la app. */
    fun scrollable(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || !node.isVisibleToUser) return
            if (node.isScrollable) {
                val r = Rect().also { node.getBoundsInScreen(it) }
                if (r.width() * r.height() > bestArea) { bestArea = r.width() * r.height(); best = node }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        (service.screen.appWindow()?.root ?: service.rootInActiveWindow)?.let { visit(it, 0) }
        return best
    }
}
