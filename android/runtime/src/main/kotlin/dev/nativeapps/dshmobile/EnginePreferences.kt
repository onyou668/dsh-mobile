package dev.nativeapps.dshmobile

import android.content.SharedPreferences

fun SharedPreferences.saveEngineSelection(mode: String, remote: String): Boolean {
    val previousMode = getString("mode", null)
    val previousRemote = getString("remote", null)
    if (edit().putString("mode", mode).putString("remote", remote).commit()) return true
    // SharedPreferences updates its in-memory state even when the disk write fails.
    edit().putString("mode", previousMode).putString("remote", previousRemote).apply()
    return false
}
