// SettingsCard — one card of rows on the settings screen.
//
// After Sts2MobileLauncher's settings (MIT): every row is a title and a short
// hint, with a switch, a value that opens a list, or nothing. A row commits
// as it is changed.

package dev.sts2ds.launcher

import android.app.AlertDialog
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.annotation.StringRes
import dev.sts2ds.R

/** A row, for changing it after it is built. */
class SettingsRow(private val view: View) {
    var enabled: Boolean
        get() = view.isEnabled
        set(value) {
            view.isEnabled = value
            view.isFocusable = value
            view.alpha = if (value) 1f else DISABLED_ALPHA
        }

    fun title(@StringRes text: Int) = view.findViewById<TextView>(R.id.setting_title).setText(text)

    fun hint(@StringRes text: Int) = view.findViewById<TextView>(R.id.setting_hint).setText(text)

    fun value(text: String) {
        val label: TextView = view.findViewById(R.id.setting_value)
        label.text = text
        label.visibility = View.VISIBLE
    }

    private companion object {
        const val DISABLED_ALPHA = 0.5f
    }
}

/** Adds a card titled [title] to [column]. */
class SettingsCard(column: ViewGroup, @StringRes title: Int) {

    /** What a text row's dialog accepts. */
    enum class Input(val type: Int) {
        LINE(InputType.TYPE_CLASS_TEXT),
        LINES(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE),
    }

    private val context = column.context
    private val inflater = LayoutInflater.from(context)

    // Where new rows go: the card, or its folded part once [advanced] is called.
    private var rows = inflater.inflate(R.layout.item_setting_card, column, false) as LinearLayout

    init {
        rows.findViewById<TextView>(R.id.card_title).setText(title)
        val margins = rows.layoutParams as ViewGroup.MarginLayoutParams
        margins.bottomMargin = dp(CARD_GAP_DP)
        column.addView(rows)
    }

    fun switch(@StringRes title: Int, @StringRes hint: Int, initial: Boolean, onChange: (Boolean) -> Unit): SettingsRow {
        val view = inflate(title, hint)
        val toggle: Switch = view.findViewById(R.id.setting_switch)
        toggle.visibility = View.VISIBLE
        toggle.isChecked = initial
        view.setOnClickListener {
            toggle.toggle()
            onChange(toggle.isChecked)
        }
        return SettingsRow(view)
    }

    /** One of [values], named by [name], starting on [initial]. */
    fun <T> choice(
        @StringRes title: Int,
        @StringRes hint: Int,
        values: List<T>,
        initial: T,
        name: (T) -> String,
        onChange: (T) -> Unit,
    ): SettingsRow {
        // An unlisted value (set in-game) is offered as itself, first.
        val options = if (initial in values) values else listOf(initial) + values
        val names = options.map(name).toTypedArray()
        var current = options.indexOf(initial)

        val view = inflate(title, hint)
        val row = SettingsRow(view)
        row.value(names[current])
        view.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle(title)
                .setSingleChoiceItems(names, current) { dialog, position ->
                    dialog.dismiss()
                    if (position != current) {
                        current = position
                        row.value(names[position])
                        onChange(options[position])
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        return row
    }

    /** Free text, typed in a dialog that explains it with [help]; the row shows it through [name]. */
    fun text(
        @StringRes title: Int,
        @StringRes hint: Int,
        @StringRes help: Int,
        input: Input,
        initial: String,
        name: (String) -> String,
        onChange: (String) -> Unit,
    ): SettingsRow {
        var current = initial
        val view = inflate(title, hint)
        val row = SettingsRow(view)
        row.value(name(current))
        view.setOnClickListener {
            val field = EditText(context).apply {
                inputType = input.type
                setText(current)
                setSelection(text.length)
            }
            val frame = FrameLayout(context).apply {
                setPadding(dp(DIALOG_INSET_DP), 0, dp(DIALOG_INSET_DP), 0)
                addView(field)
            }
            AlertDialog.Builder(context)
                .setTitle(title)
                .setMessage(help)
                .setView(frame)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    current = field.text.toString().trim()
                    row.value(name(current))
                    onChange(current)
                }
                .show()
        }
        return row
    }

    fun action(@StringRes title: Int, @StringRes hint: Int, onClick: (SettingsRow) -> Unit): SettingsRow {
        val view = inflate(title, hint)
        val row = SettingsRow(view)
        view.setOnClickListener { onClick(row) }
        return row
    }

    /** Folds every row added after this one, until it is opened. */
    fun advanced() {
        val folded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        action(R.string.settings_advanced_show, R.string.settings_advanced_hint) { row ->
            val open = folded.visibility != View.VISIBLE
            folded.visibility = if (open) View.VISIBLE else View.GONE
            row.title(if (open) R.string.settings_advanced_hide else R.string.settings_advanced_show)
        }
        rows.addView(folded)
        rows = folded
    }

    private fun inflate(@StringRes title: Int, @StringRes hint: Int): View {
        val view = inflater.inflate(R.layout.item_setting, rows, false)
        view.findViewById<TextView>(R.id.setting_title).setText(title)
        view.findViewById<TextView>(R.id.setting_hint).setText(hint)
        rows.addView(view)
        return view
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val CARD_GAP_DP = 12
        const val DIALOG_INSET_DP = 20
    }
}
