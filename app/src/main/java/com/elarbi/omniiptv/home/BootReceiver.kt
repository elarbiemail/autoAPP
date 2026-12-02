package com.elarbi.omniiptv.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.elarbi.omniiptv.data.Launcher
import com.elarbi.omniiptv.ui.AppActions

/** Allumage du téléviseur : ouvre Omni IPTV si demandé (Réglages > Lanceur du téléviseur). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Launcher.bootStart(context) || Launcher.isSystemHome(context)) return
        try { AppActions.openTvHome(context, null) } catch (_: Throwable) {}
    }
}
