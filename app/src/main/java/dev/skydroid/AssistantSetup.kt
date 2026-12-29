package dev.skydroid

import android.app.KeyguardManager
import android.app.role.RoleManager
import android.app.role.RoleManager.ROLE_ASSISTANT
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal fun Context.isDefaultAssistant() = runCatching {
    getSystemService(RoleManager::class.java)?.isRoleHeld(ROLE_ASSISTANT) == true
}.getOrDefault(false)

internal fun Context.isUnlocked() =
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        getSystemService(PowerManager::class.java)?.isInteractive == true

internal class AssistantSetup(private val activity: ComponentActivity) : AssistantShortcut {
    private val roles = activity.getSystemService(RoleManager::class.java)
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val available get() = runCatching { roles?.isRoleAvailable(ROLE_ASSISTANT) == true }.getOrDefault(false)
    private val request = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (activity.isDefaultAssistant()) instructions()
    }

    override fun offerIfEligible() {
        if (AssistantPolicy.offer(prefs.getInt(USES, 0), prefs.getBoolean(SEEN, false),
                available, activity.isDefaultAssistant())) settings()
    }

    override fun settings() {
        if (activity.isFinishing || activity.isDestroyed || !activity.isUnlocked()) return
        if (activity.isDefaultAssistant()) return instructions()
        prefs.edit().putBoolean(SEEN, true).apply()
        MaterialAlertDialogBuilder(activity)
            .setTitle("Start SkyDroid with the power button")
            .setMessage("Select SkyDroid as your default assistant. On supported phones, hold the power button while unlocked to start from any app.\n\nAndroid asks each time. Once you approve, SkyDroid shares your screen and microphone with OpenAI and can control your phone.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Choose assistant") { _, _ -> chooseDefault() }.show()
    }

    private fun instructions() {
        MaterialAlertDialogBuilder(activity)
            .setTitle("SkyDroid is your default assistant")
            .setMessage("Hold the power button on your unlocked phone, then approve screen sharing. Tap the waveform to stop.\n\nIf the power menu opens, search phone settings for “Press and hold power button” and select Digital assistant. Some phones use a different assistant gesture.")
            .setPositiveButton("Done", null)
            .setNeutralButton("Change assistant") { _, _ -> chooseDefault(showTips = false) }
            .show()
    }

    // Some devices report the role as available but reject createRequestRoleIntent.
    private fun chooseDefault(showTips: Boolean = true) {
        val opened = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
            .any { action ->
                runCatching {
                    if (showTips) request.launch(Intent(action)) else activity.startActivity(Intent(action))
                }.isSuccess
            }
        if (!opened) Toast.makeText(activity, "Search phone settings for Digital assistant app.", Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val PREFS = "skydroid-assistant"
        private const val USES = "connected-sessions"
        private const val SEEN = "offered"

        fun sessionReady(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val uses = prefs.getInt(USES, 0)
            if (uses < AssistantPolicy.OFFER_AFTER) prefs.edit().putInt(USES, uses + 1).apply()
        }
    }
}
