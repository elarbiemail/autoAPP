package com.elarbi.omniiptv.ime

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo

/**
 * Clavier Omni : arabe, français (AZERTY) et anglais (QWERTY), pilotable à la télécommande.
 * La touche 🌐 change la langue de SAISIE uniquement : la langue de l'interface (Android, Omni)
 * ne bouge pas. Adresses, e-mails et mots de passe s'ouvrent en clavier latin.
 */
class OmniKeyboardService : InputMethodService() {
    private var kv: KeyboardView? = null
    private var lang = "fr"
    private var sym = false
    /** 0 : minuscules, 1 : une majuscule, 2 : verrouillage. */
    private var shift = 0
    private var lastShiftAt = 0L

    override fun onCreateInputView(): View {
        val v = KeyboardView(this) { press(it) }
        kv = v
        refresh()
        return v
    }

    /** Pas de plein écran (sur un téléviseur, le champ de l'application reste visible). */
    override fun onEvaluateFullscreenMode() = false

    /** Les télécommandes se déclarent parfois comme clavier physique : le clavier s'affiche quand même. */
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val latinField = cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )
        lang = KPrefs.lang(this)
        if (latinField && lang == "ar" && KPrefs.latinForUrls(this)) lang = KPrefs.lastLatin(this)
        sym = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        shift = 0
        refresh()
        if (!restarting) kv?.home()
    }

    private fun enterLabel(): String {
        val ei = currentInputEditorInfo ?: return "↵"
        if (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "↵"
        return when (ei.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> "🔍"
            EditorInfo.IME_ACTION_GO -> "Aller"
            EditorInfo.IME_ACTION_NEXT -> "Suivant"
            EditorInfo.IME_ACTION_SEND -> "Envoyer"
            EditorInfo.IME_ACTION_DONE -> "OK"
            else -> "↵"
        }
    }

    private fun refresh() {
        val v = kv ?: return
        v.rows = Layouts.build(lang, sym, enterLabel())
        v.upper = shift > 0 && lang != "ar" && !sym
        v.shiftOn = shift > 0
    }

    private fun nextLang() {
        val l = KPrefs.langs(this)
        lang = l[(l.indexOf(lang) + 1) % l.size]
        KPrefs.setLang(this, lang)
        sym = false; shift = 0
        refresh()
    }

    private fun press(k: Key) {
        val ic = currentInputConnection ?: return
        when (k.code) {
            Key.DEL -> {
                val sel = ic.getSelectedText(0)
                if (!sel.isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingText(1, 0)
            }
            Key.SHIFT -> {
                val now = System.currentTimeMillis()
                shift = when {
                    shift == 0 -> 1
                    shift == 1 && now - lastShiftAt < 600 -> 2
                    else -> 0
                }
                lastShiftAt = now
                refresh()
            }
            Key.LANG -> nextLang()
            Key.SYM -> { sym = true; refresh() }
            Key.ABC -> { sym = false; refresh() }
            Key.LEFT -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT)
            Key.RIGHT -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_RIGHT)
            Key.ENTER -> enter()
            else -> {
                val text = if (shift > 0 && lang != "ar" && !sym) k.out.uppercase() else k.out
                ic.commitText(text, 1)
                if (shift == 1) { shift = 0; refresh() }
            }
        }
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo
        val action = (ei?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = ei == null || (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        when {
            ei != null && (ei.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 && noAction -> ic.commitText("\n", 1)
            !noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED -> {
                ic.performEditorAction(action)
                if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_PREVIOUS) requestHideSelf(0)
            }
            else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    // ---------------- Télécommande ----------------
    private fun navKey(code: Int) = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
        code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
        code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        code == KeyEvent.KEYCODE_LANGUAGE_SWITCH

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val v = kv
        if (v == null || !isInputViewShown || !navKey(keyCode)) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> v.move(-1, 0)
            KeyEvent.KEYCODE_DPAD_DOWN -> v.move(1, 0)
            KeyEvent.KEYCODE_DPAD_LEFT -> v.move(0, -1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> v.move(0, 1)
            KeyEvent.KEYCODE_LANGUAGE_SWITCH -> if (event.repeatCount == 0) nextLang()
            else -> {
                val k = v.selected() ?: return true
                if (!v.showSel) { v.showSel = true; return true }
                if (event.repeatCount == 0 || k.repeat) press(k)
            }
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (kv != null && isInputViewShown && navKey(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }
}
