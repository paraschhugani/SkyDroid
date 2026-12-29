package dev.skydroid

import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.content.Context

/** Only the controller supplies a digital assistant. */
internal interface AssistantShortcut {
    fun offerIfEligible()
    fun settings()
}

/** A fresh system prompt per gesture, shared by the home button and the assistant. */
internal object ScreenConsent {
    var pending = false
        private set

    fun request(context: Context, launch: (Intent) -> Unit): Boolean {
        if (pending) return false
        pending = true
        try {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            val prompt = if (Build.VERSION.SDK_INT >= 34)
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent()
            launch(prompt)
            return true
        } catch (error: Exception) {
            pending = false
            throw error
        }
    }

    fun finished() { pending = false }
}
