package app.sbridge.android

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** Reuse rows across service updates so TalkBack keeps its focus. */
internal class PezhvakPanel(context: Context) : LinearLayout(context) {
    private val values = mutableMapOf<Int, TextView>()

    fun configure(labels: List<Int>, appearance: Int, ink: Int) = apply {
        orientation = VERTICAL
        val gap = (4 * resources.displayMetrics.density).roundToInt()
        val config = resources.configuration
        val stacked = config.screenWidthDp < 340 || config.fontScale >= 1.3f
        val labelInk = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        for (label in labels) {
            val line = LinearLayout(context).apply {
                orientation = if (stacked) VERTICAL else HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = 8 * gap
                setPaddingRelative(0, gap, 0, gap)
                ViewCompat.setScreenReaderFocusable(this, true)
            }
            fun field(end: Boolean) = TextView(context).apply {
                setTextAppearance(appearance)
                setTextColor(if (end) ink else labelInk)
                letterSpacing = 0f
                gravity = if (end && !stacked) Gravity.END else Gravity.START
                val params = if (stacked) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (end) marginStart = 3 * gap
                    }
                line.addView(this, params)
            }
            field(false).setText(label)
            values[label] = field(true)
            addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    fun show(label: Int, value: Int) {
        val field = values.getValue(label)
        if (field.tag == value) return
        field.tag = value
        field.setText(value)
    }
}
