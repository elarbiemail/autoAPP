package com.elarbi.omnilive

import android.os.Bundle
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity

/** Aide complète et « À propos » (page locale assets/aide.html). */
class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        web.setBackgroundColor(0xFF14141C.toInt())
        setContentView(web)
        val anchor = intent.getStringExtra("anchor")
        web.loadUrl("file:///android_asset/aide.html" + (if (anchor.isNullOrEmpty()) "" else "#$anchor"))
        title = if (anchor == "apropos") "À propos" else "Aide"
    }
}
