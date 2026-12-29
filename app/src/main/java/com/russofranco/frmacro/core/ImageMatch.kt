package com.russofranco.frmacro.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Imagen en memoria: píxeles 0xAARRGGBB por filas. */
class Pixels(val width: Int, val height: Int, val data: IntArray)

/** Busca un recorte dentro de una captura. Tolera pequeños cambios de brillo y de compresión, no de tamaño. */
object ImageMatch {
    class Hit(val x: Int, val y: Int, val score: Int)

    /** Rejilla de promedios RGB; cada celda resume un cuadrado de [cell] píxeles y hay una cada [step]. */
    private class Grid(val width: Int, val height: Int, val data: ShortArray)

    private fun grid(image: Pixels, step: Int, cell: Int): Grid {
        val w = (image.width - cell) / step + 1
        val h = (image.height - cell) / step + 1
        val out = ShortArray(w * h * 3)
        val area = cell * cell
        var o = 0
        for (gy in 0 until h) for (gx in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (y in gy * step until gy * step + cell) {
                var i = y * image.width + gx * step
                repeat(cell) { val c = image.data[i++]; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 }
            }
            out[o++] = (r / area).toShort(); out[o++] = (g / area).toShort(); out[o++] = (b / area).toShort()
        }
        return Grid(w, h, out)
    }

    /**
     * @param minimum parecido exigido, de 0 a 100
     * @return la mejor coincidencia (esquina superior izquierda), o null
     */
    fun find(screen: Pixels, wanted: Pixels, minimum: Int): Hit? {
        if (wanted.width < 8 || wanted.height < 8 || wanted.width > screen.width || wanted.height > screen.height) return null

        // 1. Búsqueda aproximada con imágenes reducidas
        val half = (sqrt(wanted.width * wanted.height / 150.0) / 2).toInt().coerceIn(2, minOf(wanted.width, wanted.height) / 4)
        val cell = half * 2
        val coarse = grid(screen, half, cell)
        val small = grid(wanted, cell, cell)
        val spanX = coarse.width - (small.width - 1) * 2
        val spanY = coarse.height - (small.height - 1) * 2
        val offsets = IntArray(small.width * small.height) { (it / small.width * 2 * coarse.width + it % small.width * 2) * 3 }
        val scorer = Scorer(small.data)
        val best = ArrayList<Hit>()
        for (y in 0 until spanY) for (x in 0 until spanX) {
            val base = (y * coarse.width + x) * 3
            val score = scorer.score { i, c -> coarse.data[base + offsets[i] + c].toInt() }
            if (best.size == CANDIDATES && score <= best.last().score) continue
            // De cada zona sólo interesa el mejor
            val near = best.indexOfFirst { abs(it.x - x) <= 2 && abs(it.y - y) <= 2 }
            if (near >= 0) { if (best[near].score >= score) continue; best.removeAt(near) } else if (best.size == CANDIDATES) best.removeAt(best.lastIndex)
            val at = best.indexOfFirst { it.score < score }.let { if (it < 0) best.size else it }
            best.add(at, Hit(x, y, score))
        }

        // 2. Posición exacta de los mejores candidatos
        val rough = exact(screen, wanted, 400)
        val fine = exact(screen, wanted, 4000)
        var result: Hit? = null
        for (candidate in best) {
            var local = Hit(0, 0, -1)
            for (y in candidate.y * half - half..candidate.y * half + half) for (x in candidate.x * half - half..candidate.x * half + half) {
                if (x < 0 || y < 0 || x + wanted.width > screen.width || y + wanted.height > screen.height) continue
                val score = rough(x, y)
                if (score > local.score) local = Hit(x, y, score)
            }
            if (local.score < 0) continue
            val score = fine(local.x, local.y) / 10
            if (score >= minimum && score > (result?.score ?: -1)) result = Hit(local.x, local.y, score)
        }
        return result
    }

    /** Un recorte de un solo color coincide con cualquier zona parecida: no sirve para buscar. */
    fun isPlain(image: Pixels): Boolean = (0..2).all { c ->
        val values = image.data.map { it shr c * 8 and 255 }
        val mean = values.average()
        sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size) < 6
    }

    private fun exact(screen: Pixels, wanted: Pixels, samples: Int): (Int, Int) -> Int {
        val step = maxOf(1, sqrt(wanted.width * wanted.height / samples.toDouble()).toInt())
        val xs = IntArray((wanted.width + step - 1) / step) { it * step }
        val ys = IntArray((wanted.height + step - 1) / step) { it * step }
        val sample = ShortArray(xs.size * ys.size * 3)
        val offsets = IntArray(xs.size * ys.size)
        var i = 0
        for (y in ys) for (x in xs) {
            val color = wanted.data[y * wanted.width + x]
            for (c in 0..2) sample[i * 3 + c] = (color shr 16 - c * 8 and 255).toShort()
            offsets[i++] = y * screen.width + x
        }
        val scorer = Scorer(sample)
        return { x, y ->
            val base = y * screen.width + x
            scorer.score { n, c -> screen.data[base + offsets[n]] shr 16 - c * 8 and 255 }
        }
    }

    /** Parecido de 0 a 1000: correlación (forma y color) menos la diferencia media de brillo. */
    private class Scorer(private val wanted: ShortArray) {
        private val mean = wanted.sumOf { it.toInt() }.toDouble() / wanted.size
        private val deviation = sqrt(wanted.sumOf { (it - mean) * (it - mean) })
        private val flat = deviation / sqrt(wanted.size.toDouble()) < 4 // Un color liso no tiene forma que comparar

        inline fun score(value: (Int, Int) -> Int): Int {
            var sum = 0L; var squares = 0L; var product = 0L; var difference = 0L
            for (i in 0 until wanted.size / 3) for (c in 0..2) {
                val v = value(i, c)
                val w = wanted[i * 3 + c].toInt()
                sum += v; squares += v * v; product += v * w; difference += abs(v - w)
            }
            val n = wanted.size.toDouble()
            val apart = difference / n / 255
            if (flat) return ((1 - apart * 4) * 1000).toInt().coerceAtLeast(0)
            val other = squares - sum * sum / n
            if (other < n * 4) return 0
            return (((product - mean * sum) / (deviation * sqrt(other)) - apart) * 1000).toInt().coerceIn(0, 1000)
        }
    }

    private const val CANDIDATES = 24
}
