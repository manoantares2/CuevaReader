package com.manu.reader

import android.content.res.Configuration
import android.widget.ImageButton
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import com.google.android.material.color.MaterialColors

internal object ThemeMode {
    fun bind(activity: AppCompatActivity, button: ImageButton) {
        fun updateButton() {
            val isDark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            button.setImageResource(if (isDark) R.drawable.ic_light_mode else R.drawable.ic_dark_mode)
            button.contentDescription = activity.getString(if (isDark) R.string.light_mode else R.string.dark_mode)
            button.tooltipText = button.contentDescription
        }

        updateButton()
        button.setOnClickListener {
            val isDark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val mode = if (isDark) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
            ThemeTransition.coverColor = MaterialColors.getColor(
                activity, com.google.android.material.R.attr.colorSurface, android.graphics.Color.BLACK,
            )
            activity.getSharedPreferences(ManuReaderApp.PREFS_UI, AppCompatActivity.MODE_PRIVATE)
                .edit { putInt(ManuReaderApp.KEY_NIGHT_MODE, mode) }
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }
}