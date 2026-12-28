package demo

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Extras: "tag" (texto de la cabecera), "mode" ("long", "pages" u otro) y "anim" (zona animada). */
class PageActivity : Activity() {
    override fun onCreate(state: Bundle?) { super.onCreate(state); build(intent) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); build(intent) }

    private fun text(value: String, size: Float) = TextView(this).apply { text = value; textSize = size; setPadding(20, 18, 20, 18); setTextColor(Color.DKGRAY) }

    private fun build(intent: Intent) {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        root.addView(text("CAB " + intent.getStringExtra("tag"), 18f).apply { setBackgroundColor(Color.YELLOW) }, -1, -2)
        if (intent.getBooleanExtra("anim", false)) root.addView(Blinker(), 200, 40)
        val rest = LinearLayout.LayoutParams(-1, 0, 1f)
        when (intent.getStringExtra("mode")) {
            "long" -> root.addView(ScrollView(this).apply {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    for (n in 1..60) addView(text("Fila numero $n valor ${n * n * 7}", 20f))
                })
            }, rest)
            "pages" -> root.addView(pages(), rest)
            else -> buttons(root)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(root)
    }

    private fun buttons(root: LinearLayout) {
        var clicks = 0
        val count = text("clics 0", 20f)
        root.addView(count)
        root.addView(Button(this).apply { text = "Sumar"; setOnClickListener { count.text = "clics ${++clicks}" } }, 400, 200)
        root.addView(EditText(this).apply { hint = "campo"; showSoftInputOnFocus = false }, -1, 120)
    }

    private fun pages(): View {
        val width = resources.displayMetrics.widthPixels
        val row = LinearLayout(this)
        for (n in 1..5) row.addView(text("PAGINA $n", 40f).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.HSVToColor(floatArrayOf(n * 60f, .3f, 1f)))
        }, width, -1)
        var page = 0
        var start = 0f
        return object : HorizontalScrollView(this) {
            override fun onInterceptTouchEvent(e: MotionEvent) = true
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (e.action == MotionEvent.ACTION_DOWN) start = e.rawX
                if (e.action == MotionEvent.ACTION_UP) {
                    if (start - e.rawX > 80) page++ else if (e.rawX - start > 80) page--
                    page = page.coerceIn(0, 4)
                    smoothScrollTo(page * width, 0)
                }
                return true
            }
        }.apply { addView(row) }
    }

    private inner class Blinker : View(this) {
        private var tick = 0
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(if (tick++ % 2 == 0) Color.RED else Color.BLUE)
            postInvalidateDelayed(300)
        }
    }
}
