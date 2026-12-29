package dev.skydroid

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal val Context.config get() = getSharedPreferences("live", Context.MODE_PRIVATE)
internal val Context.configured get() = runCatching {
    ChatAccount(applicationContext).run { connected(active()) }
}.getOrDefault(false)
internal val Context.hasMic get() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** The system grant stays in memory and is consumed once, after the activity resumes. */
abstract class SessionEntry : ComponentActivity() {
    private var waiting = false
    private var grant: Intent? = null
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!waiting) return@registerForActivityResult
        waiting = false
        ScreenConsent.finished()
        grant = if (it.resultCode == RESULT_OK) it.data else null
        if (grant == null && this is Shortcut) finish()
    }

    protected fun ready() = isUnlocked() && configured && hasMic && Controls.instance != null &&
        ShareService.active == null && (this !is Shortcut || isDefaultAssistant())

    protected fun requestScreen() {
        if (!ready() || ScreenConsent.pending) return
        try {
            ScreenConsent.request(this) { waiting = true; picker.launch(it) }
        } catch (_: Exception) {
            waiting = false
            Toast.makeText(this, "Could not open Android screen sharing.", Toast.LENGTH_LONG).show()
            if (this is Shortcut) finish()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        val data = grant ?: return
        grant = null
        if (ready()) {
            try {
                startForegroundService(Intent(this, ShareService::class.java).putExtra("grant", data))
                config.edit().putBoolean("disclosed", true).apply()
                if (this !is Shortcut) moveTaskToBack(true)
            } catch (_: Exception) {
                Toast.makeText(this, "Unable to start sharing.", Toast.LENGTH_LONG).show()
            }
        }
        if (this is Shortcut) finish()
    }

    override fun onDestroy() {
        if (waiting) ScreenConsent.finished()
        grant = null
        super.onDestroy()
    }
}

class Home : SessionEntry() {
    private lateinit var assistant: AssistantSetup
    private var pending: BrowserLogin? = null
    private var loggingOut = false
    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) requestScreen() else message("Microphone permission is off.")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        assistant = AssistantSetup(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.welcome)
        val host = findViewById<View>(R.id.welcome_page)
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        findViewById<Button>(R.id.connect).setOnClickListener {
            when {
                ShareService.active != null -> ShareService.active?.end()
                pending != null -> pending?.close()
                !configured -> login()
                else -> start()
            }
        }
        findViewById<Button>(R.id.settings).setOnClickListener {
            options()
        }
        ShareService.running.observe(this) { render() }
    }


    override fun onResume() {
        super.onResume()
        render()
        if (configured && ShareService.active == null && !ScreenConsent.pending) assistant.offerIfEligible()
    }

    private fun render() {
        val live = ShareService.active != null
        findViewById<Button>(R.id.connect).text = when {
            pending != null -> "Cancel sign-in"
            loggingOut -> "Signing out…"
            live -> "Stop SkyDroid"
            configured -> "Start SkyDroid"
            else -> "Login with ChatGPT"
        }
        findViewById<Button>(R.id.connect).isEnabled = !loggingOut
        findViewById<Button>(R.id.settings).apply {
            visibility = if (configured) View.VISIBLE else View.GONE
            isEnabled = !live && !loggingOut
        }
    }

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun login() {
        if (pending != null || loggingOut) return
        val attempt = BrowserLogin.forPreview()
        pending = attempt
        render()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val account = ChatAccount(applicationContext)
                    val id = account.active().ifBlank { account.accounts().keys.firstOrNull() }
                    account.beginSignIn(attempt, id) { uri ->
                        runOnUiThread {
                            if (pending === attempt && !isFinishing && !isDestroyed) {
                                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure {
                                    attempt.close()
                                    message("No browser is available.")
                                }
                            }
                        }
                    }
                    account.finishSignIn(attempt)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!attempt.cancelled()) message((e as? OpenAiHttp.Failure)?.message ?: "Sign-in failed. Try again.")
            } finally {
                attempt.close()
                pending = null
                if (!isDestroyed) render()
            }
        }
    }

    override fun onDestroy() {
        pending?.close()
        super.onDestroy()
    }

    private fun options() {
        MaterialAlertDialogBuilder(this).setTitle("SkyDroid settings")
            .setItems(arrayOf("Power button shortcut", "Manage usage", "Sign out")) { _, i ->
                when (i) {
                    0 -> assistant.settings()
                    1 -> startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://chatgpt.com/#settings")))
                    2 -> lifecycleScope.launch {
                        loggingOut = true
                        render()
                        try {
                            withContext(Dispatchers.IO) { ChatAccount(applicationContext).signOut() }
                        } catch (_: Exception) {
                            message("Could not confirm revocation. Check your ChatGPT settings.")
                        } finally {
                            config.edit().clear().apply()
                            loggingOut = false
                            render()
                        }
                    }
                }
            }.show()
    }

    private fun start() {
        if (Controls.instance == null) {
            MaterialAlertDialogBuilder(this).setTitle("Enable SkyDroid Controls")
                .setMessage("Accessibility lets SkyDroid read the current app and tap, scroll or type during a live session. Enable SkyDroid Controls, then return here.")
                .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        MaterialAlertDialogBuilder(this).setTitle("Start a live session?")
            .setMessage("OpenAI receives your microphone, screen video and visible app controls. SkyDroid can act across apps. Avoid sensitive screens. Tap the waveform to stop.")
            .setPositiveButton("Continue") { _, _ ->
                if (hasMic) requestScreen() else mic.launch(Manifest.permission.RECORD_AUDIO)
            }.setNegativeButton("Cancel", null).show()
    }
}
