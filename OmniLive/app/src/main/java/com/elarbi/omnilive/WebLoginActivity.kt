package com.elarbi.omnilive

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Connexion à un service dans un navigateur plein écran (session conservée).
 * Écran à part entière et non boîte de dialogue : sinon Android n'ouvre pas le clavier
 * pour les champs de la page (identifiant, mot de passe).
 */
class WebLoginActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var service: ServicesActivity.Service

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("service") ?: run { finish(); return }
        service = ServicesActivity.services.firstOrNull { it.id == id } ?: run { finish(); return }
        title = service.title

        web = WebView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            setOnTouchListener { v, _ -> if (!v.hasFocus()) v.requestFocus(); false }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = Ui.buttonRow(this,
            Ui.button(this, "Détecter la clé") { detectKey() },
            Ui.button(this, "Coller la clé") { pasteKey() },
            Ui.button(this, "Fermer") { finish() })
        bar.setPadding(16, 8, 16, 8)
        root.addView(bar)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.requestFocus(View.FOCUS_DOWN)
        web.loadUrl(service.dashboard)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    private fun detectKey() {
        val js = "(function(){return Array.from(document.querySelectorAll('input,textarea')).map(function(e){return e.value}).join('\\n')+'\\n'+document.body.innerText})()"
        web.evaluateJavascript(js) { raw ->
            val text = raw?.trim('"')?.replace("\\n", "\n") ?: ""
            val key = service.keyRegex?.let { Regex(it).find(text)?.value }
            if (key != null) { ServicesActivity.saveKey(this, service.id, key); Toast.makeText(this, "Clé enregistrée", Toast.LENGTH_SHORT).show() }
            else Toast.makeText(this, "Aucune clé visible : affichez-la sur la page puis réessayez, ou collez-la.", Toast.LENGTH_LONG).show()
        }
    }

    private fun pasteKey() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        if (t.isEmpty()) Toast.makeText(this, "Copiez d'abord la clé sur la page", Toast.LENGTH_SHORT).show()
        else { ServicesActivity.saveKey(this, service.id, t); Toast.makeText(this, "Clé enregistrée", Toast.LENGTH_SHORT).show() }
    }
}
