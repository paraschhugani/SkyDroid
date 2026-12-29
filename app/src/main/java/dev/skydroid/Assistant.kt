package dev.skydroid

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class Assistant : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }
}

class AssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?) = object : VoiceInteractionSession(this) {
        override fun onPrepareShow(args: Bundle?, showFlags: Int) {
            super.onPrepareShow(args, showFlags)
            setUiEnabled(false)
        }

        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            val decision = AssistantPolicy.entry(context.isDefaultAssistant(), context.isUnlocked(),
                ShareService.active != null || ScreenConsent.pending, true,
                context.configured, context.config.getBoolean("disclosed", false), Controls.instance != null, context.hasMic)
            hide()
            if (decision != AssistantPolicy.Entry.IGNORE) {
                val screen = if (decision == AssistantPolicy.Entry.SETUP) Home::class.java else Shortcut::class.java
                context.startActivity(Intent(context, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

class Shortcut : SessionEntry() {
    private var initial = true
    override fun onPostResume() {
        super.onPostResume()
        if (isFinishing || !initial) return
        initial = false
        if (ready() && !ScreenConsent.pending) requestScreen() else finish()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) finish()
    }
}
