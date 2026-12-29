package com.russofranco.frmacro.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StoppedException : RuntimeException("Detenida")

/** Estado de una ejecución. Puede detenerse desde cualquier hilo. */
class Run(val macro: Macro, val data: Map<String, String> = emptyMap(), private val parent: Run? = null) {
    private val stop = CountDownLatch(1)
    val stopped: Boolean get() = stop.count == 0L || parent?.stopped == true
    val depth: Int = (parent?.depth ?: 0) + 1

    fun stop() = stop.countDown()
    fun check() { if (stopped) throw StoppedException() }

    /** Espera que se interrumpe al instante si se detiene la macro. */
    fun sleep(ms: Long) {
        var left = ms
        while (left > 0) {
            check()
            val slice = if (parent == null) left else minOf(left, 50)
            stop.await(slice, TimeUnit.MILLISECONDS)
            left -= slice
        }
        check()
    }
}

/** Lo que el motor necesita del móvil. */
interface Host {
    fun execute(step: Step, run: Run)
    fun check(condition: Step, run: Run): Boolean
    fun getVariable(name: String, run: Run): String?
    fun setVariable(name: String, value: String)
    fun findMacro(id: String): Macro?
    fun log(text: String)
}

/** Ejecuta las acciones de una macro, con bloques Si / Repetir / Mientras anidados. */
class Engine(private val host: Host) {
    private class Loop(val start: Int, var remaining: Long, var count: Long, val end: Long = 0) {
        fun expired() = end != 0L && System.nanoTime() >= end
    }

    fun allowed(macro: Macro, run: Run): Boolean = macro.constraints.all { host.check(filled(it, run), run) }

    fun run(run: Run) {
        val steps = run.macro.actions
        val jumps = Blocks.match(steps)
        val loops = ArrayDeque<Loop>()
        var pc = 0

        while (pc < steps.size) {
            run.check()
            val step = steps[pc]
            if (step.off) { pc++; continue }
            when (step.type) {
                "if" -> if (!condition(step, run)) pc = jumps[pc]
                "else" -> pc = jumps[pc]  // Se llega aquí al terminar la rama "Si"
                "endif" -> Unit

                "repeat" -> {
                    // 0 = sin fin
                    val filled = filled(step, run)
                    val times = filled.long("times")
                    val seconds = filled.long("seconds")
                    if (times < 0) pc = jumps[pc]
                    else {
                        loops.addLast(Loop(pc, if (times == 0L) Long.MAX_VALUE else times, 1, if (seconds > 0) System.nanoTime() + seconds * 1_000_000_000 else 0))
                        host.setVariable("ciclo", "1")
                    }
                }
                "while" -> {
                    val current = loops.lastOrNull()?.takeIf { it.start == pc } ?: Loop(pc, 0, 0).also { loops.addLast(it) }
                    if (condition(step, run)) host.setVariable("ciclo", (++current.count).toString())
                    else { loops.removeLast(); pc = jumps[pc] }
                }
                "endrepeat" -> loops.lastOrNull()?.let { loop ->
                    run.sleep(1) // Un bucle vacío no debe acaparar el procesador
                    if (steps[loop.start].type == "while") pc = loop.start - 1
                    else if (--loop.remaining > 0 && !loop.expired()) {
                        host.setVariable("ciclo", (++loop.count).toString())
                        pc = loop.start
                    } else loops.removeLast()
                }
                "break" -> if (loops.isNotEmpty()) pc = jumps[loops.removeLast().start]

                "stop" -> return
                "run_macro" -> {
                    val target = host.findMacro(step.text("macro"))
                    if (target == null) host.log("${run.macro.name}: la macro a ejecutar ya no existe")
                    else if (run.depth >= 20) throw IllegalStateException("Demasiadas macros llamándose entre sí")
                    else run(Run(target, run.data, run))
                }
                else -> execute(step, run)
            }
            pc++
        }
    }

    private fun execute(step: Step, run: Run) {
        try {
            val filled = filled(step, run)
            if (step.type == "wait" && run.macro.speed != 100) for (key in listOf("ms", "random")) filled.set(key, filled.long(key) * 100 / run.macro.speed)
            host.execute(filled, run)
        } catch (e: StoppedException) {
            throw e
        } catch (e: Exception) {
            host.log("${run.macro.name}: ${step.spec?.label ?: step.type}: ${e.message ?: e.javaClass.simpleName}")
            if (run.macro.stopOnError) throw IllegalStateException("Detenida por un error", e)
        }
    }

    private fun condition(step: Step, run: Run): Boolean {
        val condition = step.condition() ?: return true
        return host.check(filled(condition, run), run) != step.bool("not")
    }

    /** Sustituye las variables de todos los parámetros. */
    private fun filled(step: Step, run: Run): Step {
        val copy = step.copy()
        for (key in step.params.keys()) {
            val value = step.params.get(key)
            if (value is String && '{' in value) copy.set(key, Expressions.fill(value) { host.getVariable(it, run) })
        }
        return copy
    }
}

object Blocks {
    private val opening = setOf("if", "repeat", "while")

    /**
     * Destino de salto de cada bloque: "if" -> su "else" o "endif"; "else" -> "endif";
     * "repeat"/"while" -> "endrepeat". Si falta el cierre, el bloque llega hasta el final.
     */
    fun match(steps: List<Step>): IntArray {
        val target = IntArray(steps.size) { steps.size }
        val stack = ArrayDeque<Int>()
        steps.forEachIndexed { i, step ->
            when (step.type) {
                in opening -> stack.addLast(i)
                "else" -> if (stack.isNotEmpty() && steps[stack.last()].type == "if") {
                    target[stack.removeLast()] = i
                    stack.addLast(i)
                }
                "endif" -> closing(stack, steps, setOf("if", "else"))?.let { target[it] = i }
                "endrepeat" -> closing(stack, steps, setOf("repeat", "while"))?.let { target[it] = i }
            }
        }
        return target
    }

    private fun closing(stack: ArrayDeque<Int>, steps: List<Step>, types: Set<String>): Int? =
        if (stack.isNotEmpty() && steps[stack.last()].type in types) stack.removeLast() else null

    /** Sangría de cada paso, para mostrarlo en la lista. */
    fun indents(steps: List<Step>): List<Int> {
        var level = 0
        return steps.map { step ->
            if (step.type == "endif" || step.type == "endrepeat") level = maxOf(0, level - 1)
            val shown = if (step.type == "else") maxOf(0, level - 1) else level
            if (step.type in opening) level++
            shown
        }
    }

    /** Devuelve un aviso si los bloques no están bien cerrados. */
    fun problem(steps: List<Step>): String? {
        val stack = ArrayDeque<String>()
        for (step in steps) when (step.type) {
            "if" -> stack.addLast("if")
            "repeat", "while" -> stack.addLast("loop")
            "else" -> if (stack.lastOrNull() != "if") return "Hay un \"Si no\" sin su \"Si\""
            "endif" -> if (stack.removeLastOrNull() != "if") return "Hay un \"Fin del Si\" sin su \"Si\""
            "endrepeat" -> if (stack.removeLastOrNull() != "loop") return "Hay un \"Fin de repetir\" sin su comienzo"
        }
        return if (stack.isEmpty()) null else if (stack.last() == "if") "Falta un \"Fin del Si\"" else "Falta un \"Fin de repetir\""
    }
}
