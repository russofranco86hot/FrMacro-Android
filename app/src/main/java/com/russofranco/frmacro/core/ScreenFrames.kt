package com.russofranco.frmacro.core

/** Filas de píxeles 0xAARRGGBB. */
typealias Rows = Array<IntArray>

/**
 * Aprende qué zonas se mueven solas (anuncios, vídeos, cursores): que cambien no significa
 * que la página haya avanzado.
 */
class AnimationMask(width: Int, height: Int) {
    private val columns = (width + CELL - 1) / CELL
    private val rows = (height + CELL - 1) / CELL
    private val stepsSeen = IntArray(columns * rows)
    private val thisStep = BooleanArray(columns * rows)

    fun beginStep() = thisStep.fill(false)

    /** Compara dos imágenes tomadas sin tocar nada. Devuelve true si no se mueve nada. */
    fun observe(before: Rows, after: Rows, settled: Boolean): Boolean {
        var still = true
        countChanges(before, after).forEachIndexed { i, changed ->
            if (changed > 0) {
                still = false
                if (settled && !thisStep[i]) { thisStep[i] = true; stepsSeen[i]++ }
            }
        }
        return still
    }

    fun isRealChange(before: Rows, after: Rows): Boolean {
        val animated = BooleanArray(stepsSeen.size) { isAnimatedNear(it % columns, it / columns) }
        // Si se mueve casi todo (un vídeo a pantalla completa) no hay forma de distinguirlo
        val useMask = animated.count { it } <= animated.size / 2
        var pixels = 0
        countChanges(before, after).forEachIndexed { i, changed -> if (!useMask || !animated[i]) pixels += changed }
        return pixels >= MIN_PIXELS
    }

    /** El cambio afecta a una zona pequeña: podría ser un anuncio o un cursor y no la página. */
    fun isSmallChange(before: Rows, after: Rows): Boolean = countChanges(before, after).count { it > 0 } <= stepsSeen.size / 10

    private fun isAnimatedNear(column: Int, row: Int): Boolean {
        for (y in maxOf(0, row - 1)..minOf(rows - 1, row + 1))
            for (x in maxOf(0, column - 1)..minOf(columns - 1, column + 1)) {
                val i = y * columns + x
                if (thisStep[i] || stepsSeen[i] >= 2) return true
            }
        return false
    }

    private fun countChanges(a: Rows, b: Rows): IntArray {
        val changes = IntArray(stepsSeen.size)
        for (y in 0 until minOf(a.size, b.size)) {
            val rowA = a[y]
            val rowB = b[y]
            val cellRow = y / CELL * columns
            for (x in rowA.indices) if (rowA[x] != rowB[x]) changes[cellRow + x / CELL]++
        }
        return changes
    }

    companion object {
        private const val CELL = 24
        private const val MIN_PIXELS = 200 // Un cursor de texto ocupa menos
    }
}

enum class Stitch { ADDED, GUESSED, NO_MOVEMENT, FULL }

/**
 * Une imágenes de un contenido que se desplaza hacia arriba en una sola imagen larga.
 * Tolera barras fijas arriba, abajo y a los lados.
 */
class ImageStitcher(private val maxPixels: Long = 30_000_000) {
    private val result = ArrayList<IntArray>()
    private var previous: Hashes? = null
    private lateinit var previousFrame: Rows
    private var offset = 0
    private var lastShift = 0

    val rows: List<IntArray> get() = result

    private class Hashes(val values: LongArray, val informative: BooleanArray)

    fun add(frame: Rows): Stitch {
        val height = frame.size
        // El margen derecho suele ser la barra de scroll
        val columns = IntArray(frame[0].size - minOf(24, frame[0].size / 10)) { it }
        val current = hash(frame, columns)
        val before = previous
        if (before == null) {
            result.addAll(frame)
            remember(frame, current)
            return Stitch.ADDED
        }

        val same = (0 until height).count { current.values[it] == before.values[it] }
        if (same == height) return Stitch.NO_MOVEMENT

        var header = 0
        while (current.values[header] == before.values[header]) header++
        var footer = 0
        while (current.values[height - 1 - footer] == before.values[height - 1 - footer]) footer++

        var shift = findShift(current, before, header, height - footer)
        if (shift == 0) {
            if (same >= height * 0.95) return Stitch.NO_MOVEMENT // Sólo cambió un detalle
            shift = findShiftInMovingColumns(frame, columns, header, height - footer)
        }
        val found = shift > 0
        if (found) lastShift = shift else shift = if (lastShift > 0) lastShift else height

        if ((offset + shift + height).toLong() * frame[0].size > maxPixels) return Stitch.FULL

        // La barra fija de arriba no debe tapar lo ya guardado; la de abajo la cubre el contenido nuevo
        var firstRow = if (shift >= height) 0 else header
        var keep = offset + shift + firstRow
        if (keep > result.size) { firstRow -= keep - result.size; keep = result.size }
        result.subList(keep, result.size).clear()
        for (y in firstRow until height) result.add(frame[y])

        offset += shift
        remember(frame, current)
        return if (found) Stitch.ADDED else Stitch.GUESSED
    }

    private fun remember(frame: Rows, hashes: Hashes) { previousFrame = frame; previous = hashes }

    private fun hash(frame: Rows, columns: IntArray): Hashes {
        val values = LongArray(frame.size)
        val informative = BooleanArray(frame.size)
        for (y in frame.indices) {
            val row = frame[y]
            var hash = -3750763034362895579L
            val first = row[columns[0]]
            var varied = false
            for (x in columns) {
                hash = (hash xor (row[x].toLong() and 0xFFFFFFFFL)) * 1099511628211L
                if (row[x] != first) varied = true
            }
            values[y] = hash
            informative[y] = varied || (y > 0 && hash != values[y - 1])
        }
        return Hashes(values, informative)
    }

    // Un menú lateral fijo impide que coincidan filas completas: se usan sólo las columnas que cambian
    private fun findShiftInMovingColumns(frame: Rows, columns: IntArray, top: Int, bottom: Int): Int {
        val moving = columns.filter { x -> (top until bottom).any { frame[it][x] != previousFrame[it][x] } }.toIntArray()
        if (moving.size < 8) return 0
        return findShift(hash(frame, moving), hash(previousFrame, moving), top, bottom)
    }

    private fun findShift(current: Hashes, before: Hashes, top: Int, bottom: Int): Int {
        var best = 0
        var bestScore = 0.0
        var bestRatio = 0.0
        var lastRatio = 0.0
        for (shift in 1..(bottom - top - MIN_ROWS)) {
            var total = 0
            var matched = 0
            for (y in top until bottom - shift) {
                // Las filas lisas coinciden con cualquier zona en blanco: no aportan nada
                if (!current.informative[y] && !before.informative[y + shift]) continue
                total++
                if (current.values[y] == before.values[y + shift]) matched++
            }
            if (total < MIN_ROWS) continue
            val ratio = matched.toDouble() / total
            if (shift == lastShift) lastRatio = ratio
            if (ratio < 0.7) continue
            val score = matched / (total + 5.0) // Penaliza coincidencias con muy pocas filas
            if (score > bestScore) { bestScore = score; bestRatio = ratio; best = shift }
        }
        // En contenido repetitivo encajan varios desplazamientos: se prefiere el habitual
        return if (best != 0 && lastRatio >= bestRatio) lastShift else best
    }

    companion object { private const val MIN_ROWS = 5 }
}

enum class ScrollEnd { END, NEVER_MOVED, STOPPED, LIMIT, APP_CHANGED }

/** Avanza la pantalla y avisa de cada cambio, hasta que deja de cambiar. */
object ScrollLoop {
    /** Una captura: [rows] es la zona que se compara y [image] lo que se guarda. */
    class Frame<T>(val rows: Rows, val image: T)

    interface Screen<T> {
        fun grab(): Frame<T>
        fun discard(frame: Frame<T>)
        fun advance()
        fun sleep(ms: Long)
        fun sameApp(): Boolean
    }

    /**
     * @param onChange recibe cada imagen nueva y su número desde 1 (queda como responsable de ella);
     *                 devuelve false para terminar.
     */
    fun <T> run(screen: Screen<T>, delayMs: Long, stopAtEnd: Boolean, maxCaptures: Int, onChange: (Frame<T>, Int) -> Boolean): Pair<ScrollEnd, Int> {
        var frame = screen.grab()
        val mask = AnimationMask(frame.rows[0].size, frame.rows.size)
        frame = settle(screen, frame, mask)
        var last = frame.rows
        var count = 1
        if (!onChange(frame, count)) return ScrollEnd.LIMIT to count

        var still = 0
        while (true) {
            if (maxCaptures in 1..count) return ScrollEnd.LIMIT to count
            if (!screen.sameApp()) return ScrollEnd.APP_CHANGED to count
            screen.advance()
            screen.sleep(delayMs)
            if (!screen.sameApp()) return ScrollEnd.APP_CHANGED to count

            frame = settle(screen, screen.grab(), mask)
            frame = watchSmallChange(screen, last, frame, mask)
            if (frame.rows.size == last.size && frame.rows[0].size == last[0].size && !mask.isRealChange(last, frame.rows)) {
                screen.discard(frame)
                if (stopAtEnd && ++still >= STILL_ATTEMPTS)
                    return (if (count > 1) ScrollEnd.END else ScrollEnd.NEVER_MOVED) to count
                continue
            }
            still = 0
            last = frame.rows
            if (!onChange(frame, ++count)) return ScrollEnd.LIMIT to count
        }
    }

    // Espera a que terminen las animaciones de la página
    private fun <T> settle(screen: Screen<T>, first: Frame<T>, mask: AnimationMask): Frame<T> {
        var frame = first
        mask.beginStep()
        for (i in 0 until 4) {
            val next = screen.grab()
            if (next.rows.size != frame.rows.size || next.rows[0].size != frame.rows[0].size) { // Giro de pantalla
                screen.discard(frame)
                frame = next
                continue
            }
            val still = mask.observe(frame.rows, next.rows, i >= 2)
            screen.discard(frame)
            frame = next
            if (still) break
        }
        return frame
    }

    // Un parpadeo lento puede pasar inadvertido entre dos imágenes: se observa un poco más sin tocar nada
    private fun <T> watchSmallChange(screen: Screen<T>, last: Rows, first: Frame<T>, mask: AnimationMask): Frame<T> {
        var frame = first
        if (frame.rows.size != last.size || frame.rows[0].size != last[0].size) return frame
        for (pause in WATCH) {
            if (!mask.isRealChange(last, frame.rows) || !mask.isSmallChange(last, frame.rows)) break
            screen.sleep(pause)
            val next = screen.grab()
            if (next.rows.size != frame.rows.size || next.rows[0].size != frame.rows[0].size) { screen.discard(next); break }
            mask.observe(frame.rows, next.rows, true)
            screen.discard(frame)
            frame = next
        }
        return frame
    }

    private const val STILL_ATTEMPTS = 2

    // Pausas desiguales: Android 11 captura una vez por segundo y el cursor de texto parpadea al mismo ritmo
    private val WATCH = longArrayOf(150, 1250, 150, 1400)
}

object TextTools {
    /**
     * Añade a [all] las líneas nuevas de [page], sin repetir la parte común tras un scroll.
     * @param previous la página anterior: lo que sigue en pantalla (una cabecera fija) no es nuevo
     */
    fun merge(all: MutableList<String>, page: List<String>, previous: List<String> = emptyList()): Int {
        val max = minOf(all.size, page.size)
        for (overlap in max downTo 1) {
            if (all.subList(all.size - overlap, all.size) == page.subList(0, overlap)) {
                all.addAll(page.subList(overlap, page.size))
                return page.size - overlap
            }
        }
        // Las barras fijas rompen el solape exacto: se añade lo que no se haya visto en la zona reciente
        val recent = all.takeLast(page.size * 2 + 10).toSet() + previous
        val fresh = page.filter { it !in recent }
        all.addAll(fresh)
        return fresh.size
    }
}
