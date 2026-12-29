package dev.skydroid

internal object AssistantPolicy {
    const val OFFER_AFTER = 3
    fun offer(uses: Int, seen: Boolean, available: Boolean, held: Boolean) =
        uses >= OFFER_AFTER && !seen && available && !held

    enum class Entry { IGNORE, SETUP, SHARE }

    fun entry(held: Boolean, unlocked: Boolean, busy: Boolean, skydive: Boolean,
              connected: Boolean, disclosed: Boolean, controls: Boolean, microphone: Boolean) = when {
        !held || !unlocked || busy -> Entry.IGNORE
        !skydive || !connected || !disclosed || !controls || !microphone -> Entry.SETUP
        else -> Entry.SHARE
    }
}
