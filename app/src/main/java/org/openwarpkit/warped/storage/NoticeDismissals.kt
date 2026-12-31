package org.openwarpkit.warped.storage

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateSetOf
import androidx.core.content.edit

internal class NoticeDismissals(private val preferences: SharedPreferences) {
    private val hidden =
        mutableStateSetOf<String>().apply {
            addAll(preferences.all.filterValues { it == true }.keys)
        }

    operator fun contains(key: String) = key in hidden

    fun dismiss(key: String) {
        if (hidden.add(key)) preferences.edit { putBoolean(key, true) }
    }

    companion object {
        const val FILE = "dismissed_info"
    }
}
