package com.zentro.duoturbo

import android.content.Context

object Prefs {
    const val FF_KW = "invite,reserve,squad,duo,party,join,room,lobby,team"
    val FF_PKGS = listOf("com.dts.freefireind", "com.dts.freefiremax", "com.dts.freefireth")
    const val CODE_DEFAULT = "#FF_DUO_RING#"
    private fun sp(c: Context) = c.getSharedPreferences("duo", Context.MODE_PRIVATE)
    fun str(c: Context, k: String, d: String = "") = sp(c).getString(k, d) ?: d
    fun int(c: Context, k: String, d: Int) = sp(c).getInt(k, d)
    fun long(c: Context, k: String, d: Long) = sp(c).getLong(k, d)
    fun bool(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun put(c: Context, k: String, v: Any) {
        sp(c).edit().apply {
            when (v) { is String -> putString(k, v); is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); is Long -> putLong(k, v) }
        }.apply()
    }
    fun duoGame(c: Context): String {
        val pm = c.packageManager
        return FF_PKGS.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: launchPkg(c)
    }
    fun launchPkg(c: Context): String {
        val pm = c.packageManager
        val sel = str(c, "sel")
        if (sel.isNotBlank() && pm.getLaunchIntentForPackage(sel) != null) return sel
        return FF_PKGS.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: ""
    }
}
