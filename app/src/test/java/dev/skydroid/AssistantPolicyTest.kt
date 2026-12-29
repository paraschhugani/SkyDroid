package dev.skydroid

import org.junit.Assert.*
import org.junit.Test
import dev.skydroid.AssistantPolicy.Entry

class AssistantPolicyTest {
    @Test fun offersOnceAfterThreeSuccessfulConnections() {
        assertFalse(AssistantPolicy.offer(0, false, true, false))
        assertFalse(AssistantPolicy.offer(2, false, true, false))
        assertTrue(AssistantPolicy.offer(3, false, true, false))
        assertFalse(AssistantPolicy.offer(4, true, true, false))
    }

    @Test fun skipsUnavailableOrAlreadyChosenAssistant() {
        assertFalse(AssistantPolicy.offer(3, false, false, false))
        assertFalse(AssistantPolicy.offer(3, false, true, true))
    }

    private fun entry(held: Boolean = true, unlocked: Boolean = true, busy: Boolean = false,
                      skydive: Boolean = true, connected: Boolean = true, disclosed: Boolean = true,
                      controls: Boolean = true, microphone: Boolean = true) =
        AssistantPolicy.entry(held, unlocked, busy, skydive, connected, disclosed, controls, microphone)

    @Test fun neverStartsWhenLockedBusyOrReplaced() {
        assertEquals(Entry.IGNORE, entry(unlocked = false))
        assertEquals(Entry.IGNORE, entry(held = false))
        assertEquals(Entry.IGNORE, entry(busy = true))
        assertEquals(Entry.IGNORE, entry(unlocked = false, connected = false))
    }

    @Test fun missingSetupOrAnotherProviderRequiresRegularStart() {
        assertEquals(Entry.SETUP, entry(connected = false))
        assertEquals(Entry.SETUP, entry(disclosed = false))
        assertEquals(Entry.SETUP, entry(controls = false))
        assertEquals(Entry.SETUP, entry(microphone = false))
        assertEquals(Entry.SETUP, entry(skydive = false))
    }

    @Test fun onlyReadySkyDroidOffersScreenSharing() {
        assertEquals(Entry.SHARE, entry())
    }
}
