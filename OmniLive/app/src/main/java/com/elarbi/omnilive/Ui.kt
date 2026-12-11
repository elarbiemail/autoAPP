package com.elarbi.omnilive

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

/** Petits constructeurs de contrôles pour le panneau (créés dans le code). */
object Ui {

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun label(ctx: Context, text: String, small: Boolean = false) = TextView(ctx).apply {
        this.text = text
        setTextColor(ctx.getColor(if (small) R.color.muted else R.color.text))
        textSize = if (small) 13f else 15f
        setLineSpacing(0f, 1.15f)
        setPadding(0, dp(ctx, 6), 0, dp(ctx, 6))
    }

    fun subTitle(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        setTextColor(ctx.getColor(R.color.accent))
        textSize = 14f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(ctx, 26), 0, dp(ctx, 10))
        tag = "fold"
    }

    /** Sections ouvertes/fermées par l'utilisateur (gardé quand un onglet se reconstruit). */
    private val foldState = mutableMapOf<String, Boolean>()

    /** Section repliable : un titre « ▸ / ▾ » et son contenu (replié par défaut). */
    fun fold(ctx: Context, title: String, open: Boolean = false, fill: LinearLayout.() -> Unit): LinearLayout {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
            fill()
        }
        val header = subTitle(ctx, (if (open) "▾  " else "▸  ") + title).apply {
            isClickable = true
            setOnClickListener {
                val show = content.visibility != View.VISIBLE
                content.visibility = if (show) View.VISIBLE else View.GONE
                text = (if (show) "▾  " else "▸  ") + title
            }
        }
        return LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; addView(header); addView(content) }
    }

    /** Rend repliables les titres de section d'une page XML (tag « fold » = replié, « open » = ouvert) :
     *  le contenu d'une section va jusqu'au titre suivant. */
    fun foldSections(page: ViewGroup) {
        val kids = (0 until page.childCount).map { page.getChildAt(it) }
        kids.forEachIndexed { i, v ->
            val tag = v.tag as? String ?: return@forEachIndexed
            if (v !is TextView || (tag != "fold" && tag != "open")) return@forEachIndexed
            val body = kids.drop(i + 1).takeWhile { (it.tag as? String) != "fold" && (it.tag as? String) != "open" }
            val title = v.text.toString().removePrefix("▾  ").removePrefix("▸  ")
            var open = foldState[title] ?: (tag == "open")
            fun apply() {
                foldState[title] = open
                v.text = (if (open) "▾  " else "▸  ") + title
                body.forEach { it.visibility = if (open) View.VISIBLE else View.GONE }
            }
            v.isClickable = true
            v.setOnClickListener { open = !open; apply() }
            apply()
        }
    }

    fun switch(ctx: Context, text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
        MaterialSwitch(ctx).apply {
            this.text = text
            setTextColor(ctx.getColor(R.color.text))
            isChecked = checked
            textSize = 15f
            setPadding(0, dp(ctx, 8), 0, dp(ctx, 8))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }

    fun button(ctx: Context, text: String, tonal: Boolean = true, onClick: () -> Unit) =
        MaterialButton(ctx, null,
            if (tonal) com.google.android.material.R.attr.materialButtonOutlinedStyle
            else com.google.android.material.R.attr.materialButtonStyle).apply {
            this.text = text
            isAllCaps = false
            minHeight = dp(ctx, 52)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 4); bottomMargin = dp(ctx, 4)
            }
            setOnClickListener { onClick() }
        }

    /** Rangée de boutons de même largeur. */
    fun buttonRow(ctx: Context, vararg buttons: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEachIndexed { i, b ->
            addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = 8
            })
        }
    }

    /**
     * Curseur avec libellé. [onChange] est appelé quand l'utilisateur relâche
     * (ou à chaque mouvement si [live]).
     */
    fun slider(
        ctx: Context, title: String, from: Float, to: Float, value: Float, step: Float = 0f,
        live: Boolean = false, format: (Float) -> String = { String.format("%.2f", it) },
        onChange: (Float) -> Unit,
    ): View {
        val lbl = label(ctx, "")
        val s = Slider(ctx).apply {
            valueFrom = from
            valueTo = if (to > from) to else from + 1f
            if (step > 0f) stepSize = step
            this.value = snap(value.coerceIn(from, valueTo), from, step)
            setLabelFormatter { format(it) }
        }
        fun refresh() { lbl.text = "$title : ${format(s.value)}" }
        refresh()
        s.addOnChangeListener { _, v, fromUser ->
            refresh()
            if (fromUser && live) onChange(v)
        }
        if (!live) s.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(sl: Slider) {}
            override fun onStopTrackingTouch(sl: Slider) = onChange(sl.value)
        })
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(lbl)
            addView(s)
        }
    }

    private fun snap(v: Float, from: Float, step: Float): Float {
        if (step <= 0f) return v
        val n = Math.round((v - from) / step)
        return from + n * step
    }

    /** Liste déroulante : [labels] affichés, [onSelect] reçoit l'index choisi par l'utilisateur. */
    fun dropdown(
        ctx: Context, title: String, labels: List<String>, selected: Int, onSelect: (Int) -> Unit,
    ): View {
        val sp = Spinner(ctx)
        sp.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        if (selected in labels.indices) sp.setSelection(selected, false)
        var first = true
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (first) { first = false; if (pos == selected) return }
                onSelect(pos)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(ctx, title))
            addView(sp)
        }
    }

    /** Champ texte ou numérique appliqué à la validation du clavier. */
    /**
     * Zone de saisie : la valeur est appliquée à la validation du clavier
     * ou quand on quitte le champ (si elle a changé).
     */
    fun edit(ctx: Context, hint: String, value: String, numeric: Boolean = false, onDone: (String) -> Unit) =
        EditText(ctx).apply {
            setText(value)
            this.hint = hint
            setTextColor(ctx.getColor(R.color.text))
            setHintTextColor(ctx.getColor(R.color.muted))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = if (numeric)
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            var last = value
            fun commit() {
                val t = text.toString()
                if (t != last) { last = t; onDone(t) }
            }
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) { commit(); clearFocus() }
                false
            }
            setOnFocusChangeListener { _, has -> if (!has) commit() }
        }

    fun field(ctx: Context, title: String, value: String, numeric: Boolean, onDone: (String) -> Unit): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(ctx, title))
            addView(edit(ctx, title, value, numeric, onDone))
        }

    fun row(ctx: Context, vararg views: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }
}
