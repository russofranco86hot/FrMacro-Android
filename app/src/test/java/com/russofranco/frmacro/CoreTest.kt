package com.russofranco.frmacro

import com.russofranco.frmacro.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.util.Random

class CoreTest {
    private class FakeHost(val macros: List<Macro> = emptyList()) : Host {
        val done = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val vars = mutableMapOf<String, String>()
        override fun execute(step: Step, run: Run) = when (step.type) {
            "log" -> { done += step.text("text"); Unit }
            "set" -> { vars[step.text("var")] = if (step.text("mode") == "calc") Expressions.calculate(step.text("value")) else step.text("value") }
            "wait" -> run.sleep(step.long("ms"))
            else -> throw IllegalStateException("fallo")
        }
        override fun check(condition: Step, run: Run) = Expressions.compare(condition.text("left"), condition.text("op"), condition.text("right"))
        override fun getVariable(name: String, run: Run) = vars[name]
        override fun setVariable(name: String, value: String) { vars[name] = value }
        override fun findMacro(id: String) = macros.firstOrNull { it.id == id }
        override fun log(text: String) { logs += text }
    }

    private fun log(text: String) = Step.of("log", "text" to text)
    private fun cond(type: String, left: String, op: String, right: String) =
        Step.of(type, "cond" to Step.of("c_compare", "left" to left, "op" to op, "right" to right).toJson())

    private fun run(vararg steps: Step, macros: List<Macro> = emptyList(), stopOnError: Boolean = false): FakeHost {
        val host = FakeHost(macros)
        Engine(host).run(Run(Macro(actions = steps.toMutableList(), stopOnError = stopOnError)))
        return host
    }

    @Test fun repeatAndNestedIf() {
        val host = run(
            Step.of("repeat", "times" to 4),
            cond("if", "{ciclo}", "eq", "2"), log("dos"), Step("else"), cond("if", "{ciclo}", "gt", "3"), log("fin"), Step("endif"), log("n{ciclo}"), Step("endif"),
            Step("endrepeat"), log("z"),
        )
        assertEquals(listOf("n1", "dos", "n3", "fin", "n4", "z"), host.done)
    }

    @Test fun whileWithBreakAndNestedLoop() {
        val host = run(
            Step.of("set", "var" to "i", "value" to "0"),
            cond("while", "{i}", "lt", "10"),
            Step.of("set", "var" to "i", "mode" to "calc", "value" to "{i} + 1"),
            Step.of("repeat", "times" to 2), log("{i}.{ciclo}"), Step("endrepeat"),
            cond("if", "{i}", "eq", "2"), Step("break"), Step("endif"),
            Step("endrepeat"), log("fin"),
        )
        assertEquals(listOf("1.1", "1.2", "2.1", "2.2", "fin"), host.done)
    }

    @Test fun falseWhileAndMissingEndAreSafe() {
        assertEquals(listOf("a"), run(cond("while", "1", "eq", "2"), log("x"), Step("endrepeat"), log("a")).done)
        assertEquals(emptyList<String>(), run(cond("if", "1", "eq", "2"), log("x")).done)
        assertNotNull(Blocks.problem(listOf(Step("if"), Step("endrepeat"))))
        assertNull(Blocks.problem(listOf(Step("if"), Step("repeat"), Step("endrepeat"), Step("else"), Step("endif"))))
        assertEquals(listOf(0, 1, 2, 1, 0, 1, 0), Blocks.indents(listOf("if", "repeat", "log", "endrepeat", "else", "log", "endif").map { Step(it) }))
    }

    @Test fun errorsContinueOrStop() {
        val host = run(Step("tap"), log("sigue"))
        assertEquals(listOf("sigue"), host.done)
        assertEquals(1, host.logs.size)
        assertThrows(IllegalStateException::class.java) { run(Step("tap"), log("no"), stopOnError = true) }
    }

    @Test fun subMacroAndRecursionLimit() {
        val sub = Macro(id = "s", actions = mutableListOf(log("sub"), Step("stop"), log("no")))
        assertEquals(listOf("sub", "b"), run(Step.of("run_macro", "macro" to "s"), log("b"), macros = listOf(sub)).done)
        val self = Macro(id = "r", actions = mutableListOf(Step.of("run_macro", "macro" to "r")))
        assertThrows(IllegalStateException::class.java) { run(Step.of("run_macro", "macro" to "r"), macros = listOf(self)) }
    }

    @Test fun stopInterruptsInfiniteLoopAndWait() {
        val sub = Macro(id = "s", actions = mutableListOf(Step.of("wait", "ms" to 60000)))
        for (steps in listOf(listOf(Step.of("repeat", "times" to 0), Step("endrepeat")), listOf(Step.of("run_macro", "macro" to "s")))) {
            val run = Run(Macro(actions = steps.toMutableList()))
            Thread { Thread.sleep(100); run.stop() }.start()
            val start = System.nanoTime()
            assertThrows(StoppedException::class.java) { Engine(FakeHost(listOf(sub))).run(run) }
            assertTrue((System.nanoTime() - start) / 1_000_000 < 1000)
        }
    }

    @Test fun expressions() {
        assertEquals("14", Expressions.calculate("2 + 3 * 4"))
        assertEquals("-2.5", Expressions.calculate("-(10 - 5) / 2"))
        assertThrows(IllegalArgumentException::class.java) { Expressions.calculate("1 / 0") }
        assertThrows(IllegalArgumentException::class.java) { Expressions.calculate("hola") }
        assertTrue(Expressions.compare("10", "gt", "9"))
        assertTrue(Expressions.compare("Hola Mundo", "contains", "mundo"))
        assertEquals("a5 {no} x", Expressions.fill("a{n} {no} x") { if (it == "n") "5" else null })
        assertEquals("b", Expressions.json("""{"d":{"l":[{"n":"a"},{"n":"b"}]}}""", "d.l[1].n"))
        assertEquals("2", Expressions.json("[1,2]", "[1]"))
    }

    @Test fun macroJsonRoundTrip() {
        val macro = Macro(name = "Ñandú", triggers = mutableListOf(Step.of("t_time", "time" to "07:30")), actions = mutableListOf(cond("if", "a", "eq", "b"), Step("endif")))
        val copy = Macro.listFromJson(Macro.listToJson(listOf(macro))).single()
        assertEquals(macro.toJson().toString(), copy.toJson().toString())
        assertEquals("c_compare", copy.actions[0].condition()!!.type)
        assertNotEquals(macro.id, macro.duplicate().id)
        assertEquals("Ñandú", Macro.listFromJson(macro.toJson().toString()).single().name)
    }

    @Test fun catalogIsConsistent() {
        for (role in Role.entries) for (spec in Catalog.all(role)) {
            assertTrue(spec.type, Step(spec.type).summary().isNotBlank())
            for (field in spec.fields) field.onlyIf?.let { (key, values) ->
                val options = spec.field(key)!!.options.map { it.first }
                assertTrue("${spec.type}.${field.key}", options.containsAll(values))
            }
        }
    }

    @Test fun schedule() {
        val monday = LocalDateTime.of(2026, 12, 28, 10, 0)
        fun next(time: String, days: String) = Schedule.next(Step.of("t_time", "time" to time, "days" to days), monday)
        assertEquals(LocalDateTime.of(2026, 12, 28, 10, 30), next("10:30", "1234567"))
        assertEquals(LocalDateTime.of(2026, 12, 29, 10, 0), next("10:00", "1234567"))
        assertEquals(LocalDateTime.of(2027, 1, 4, 9, 0), next("09:00", "1"))
        assertNull(next("09:00", ""))
        assertTrue(Schedule.inRange("22:00", "06:00", "7", LocalDateTime.of(2026, 12, 28, 3, 0)))
        assertFalse(Schedule.inRange("22:00", "06:00", "1", LocalDateTime.of(2026, 12, 28, 3, 0)))
        assertTrue(Schedule.inRange("09:00", "18:00", "1", monday))
    }

    // ---------- Imágenes ----------

    private fun page(height: Int, width: Int): Rows {
        val random = Random(1)
        return Array(height) { y ->
            val text = (y / 12) % 3 != 2 && y !in 500..640
            IntArray(width) { x -> if (text && x in 5 until width - 60 && random.nextInt(3) == 0) 0xFF202020.toInt() else -1 }
        }
    }

    private fun view(page: Rows, offset: Int, height: Int, bar: Int = 0, side: Int = 0): Rows = Array(height) { y ->
        IntArray(page[0].size) { x ->
            if (y < bar || y >= height - bar || x < side) 0xFF000000.toInt() or ((y * 37 + x * 5) and 0xFFFFFF) else page[offset + y][x]
        }
    }

    private fun stitch(bar: Int, side: Int, step: Int) {
        val page = page(3000, 400)
        val stitcher = ImageStitcher()
        var offset = 0
        val results = mutableListOf(stitcher.add(view(page, 0, 600, bar, side)))
        while (results.last() != Stitch.NO_MOVEMENT) {
            offset = minOf(2400, offset + step)
            results += stitcher.add(view(page, offset, 600, bar, side))
        }
        assertFalse(results.toString(), Stitch.GUESSED in results)
        assertEquals(3000, stitcher.rows.size)
        for (y in bar until 3000 - bar) for (x in maxOf(8, side) until 340) assertEquals(page[y][x], stitcher.rows[y][x])
    }

    @Test fun stitchPlain() = stitch(0, 0, 333)
    @Test fun stitchWithBars() = stitch(50, 0, 170)
    @Test fun stitchWithSideMenu() = stitch(50, 110, 300)

    private class FakeScreen(val pages: Int, val animated: Boolean, val blink: Int = 0) : ScrollLoop.Screen<Int> {
        var page = 0
        var tick = 0
        var alive = 0
        override fun grab(): ScrollLoop.Frame<Int> {
            tick++; alive++
            val rows = Array(480) { y -> IntArray(480) { x -> if (y in 100..140 && x in page * 40..page * 40 + 60) 1 else 0 } }
            if (animated) for (y in 400..420) for (x in 0..20) rows[y][x + tick % 5 * 20] = 7
            if (blink > 0) for (y in 300..340) for (x in 0..200) rows[y][x] = tick / blink % 2 + 8
            return ScrollLoop.Frame(rows, page)
        }
        override fun discard(frame: ScrollLoop.Frame<Int>) { alive-- }
        override fun advance() { if (page < pages - 1) page++ }
        override fun sleep(ms: Long) = Unit
        override fun sameApp() = true
    }

    @Test fun scrollLoopStopsAtEndAndIgnoresAnimations() {
        for (animated in listOf(false, true)) {
            val screen = FakeScreen(8, animated)
            val seen = mutableListOf<Int>()
            val result = ScrollLoop.run(screen, 0, true, 0) { frame, _ -> seen += frame.image; true }
            assertEquals(ScrollEnd.END to 8, result)
            assertEquals((0..7).toList(), seen)
            assertEquals("imágenes sin liberar", 8, screen.alive)
        }
        for (blink in 2..4) { // Parpadeo más lento que las capturas
            val screen = FakeScreen(8, false, blink)
            assertEquals(ScrollEnd.END to 8, ScrollLoop.run(screen, 0, true, 0) { _, _ -> true })
            assertEquals(8, screen.alive)
        }
        assertEquals(ScrollEnd.NEVER_MOVED to 1, ScrollLoop.run(FakeScreen(1, false), 0, true, 0) { _, _ -> true })
        assertEquals(ScrollEnd.LIMIT to 3, ScrollLoop.run(FakeScreen(8, false), 0, true, 3) { _, _ -> true })
    }

    @Test fun mergeText() {
        val all = mutableListOf("a", "b", "c")
        assertEquals(1, TextTools.merge(all, listOf("b", "c", "d")))
        assertEquals(0, TextTools.merge(all, listOf("b", "c", "d")))
        assertEquals(1, TextTools.merge(all, listOf("Barra", "d", "e").drop(1)))
        assertEquals(listOf("a", "b", "c", "d", "e"), all)

        // Una cabecera fija no se repite por muchas páginas que se avancen
        val rows = mutableListOf<String>()
        val pages = (0..20).map { p -> listOf("Cabecera") + (p * 3..p * 3 + 4).map { "fila $it" } }
        pages.forEachIndexed { i, page -> TextTools.merge(rows, page, pages.getOrElse(i - 1) { emptyList() }) }
        assertEquals(listOf("Cabecera") + (0..64).map { "fila $it" }, rows)
    }
}
