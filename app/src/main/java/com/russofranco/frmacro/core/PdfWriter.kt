package com.russofranco.frmacro.core

import java.io.OutputStream

/** PDF con una imagen JPEG por página. Escribe sobre la marcha, así que no acumula las imágenes en memoria. */
class PdfWriter(private val out: OutputStream) {
    private val offsets = HashMap<Int, Long>()
    private var position = 0L
    private var next = 3 // 1 = catálogo, 2 = lista de páginas
    var pages = 0
        private set

    init { write("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n".toByteArray(Charsets.ISO_8859_1)) }

    private fun write(bytes: ByteArray) { out.write(bytes); position += bytes.size }
    private fun write(text: String) = write(text.toByteArray(Charsets.ISO_8859_1))
    private fun start(id: Int) { offsets[id] = position; write("$id 0 obj\n") }

    fun page(jpeg: ByteArray, width: Int, height: Int) {
        val id = next
        next += 3
        val h = PAGE_WIDTH * height / width
        start(id)
        write("<</Type/Page/Parent 2 0 R/MediaBox[0 0 $PAGE_WIDTH $h]/Contents ${id + 1} 0 R/Resources<</XObject<</I ${id + 2} 0 R>>>>>>\nendobj\n")
        val content = "q $PAGE_WIDTH 0 0 $h 0 0 cm /I Do Q"
        start(id + 1)
        write("<</Length ${content.length}>>\nstream\n$content\nendstream\nendobj\n")
        start(id + 2)
        write("<</Type/XObject/Subtype/Image/Width $width/Height $height/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length ${jpeg.size}>>\nstream\n")
        write(jpeg)
        write("\nendstream\nendobj\n")
        pages++
    }

    fun finish() {
        start(1)
        write("<</Type/Catalog/Pages 2 0 R>>\nendobj\n")
        start(2)
        write("<</Type/Pages/Count $pages/Kids[${(0 until pages).joinToString(" ") { "${3 + it * 3} 0 R" }}]>>\nendobj\n")
        val table = position
        write("xref\n0 $next\n0000000000 65535 f \n")
        for (id in 1 until next) write("%010d 00000 n \n".format(java.util.Locale.ROOT, offsets.getValue(id)))
        write("trailer\n<</Size $next/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        out.flush()
    }

    companion object {
        const val PAGE_WIDTH = 595 // Ancho de un A4 en puntos
        const val PAGE_HEIGHT = 842
    }
}
