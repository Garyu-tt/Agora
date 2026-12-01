package com.newoether.agora.api.aicore

import com.google.mlkit.genai.prompt.Candidate
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.StreamEvent
import org.junit.Assert.*
import org.junit.Test
import com.newoether.agora.data.CustomProviderNamePolicy
import com.newoether.agora.viewmodel.providerConfigurationIsValid

class AICoreProviderTest {
    @Test fun localProviderRequiresRegistrationButNotCredentials() {
        val name = AICoreProvider.PROVIDER_NAME
        assertTrue(providerConfigurationIsValid(name, "", true, true, null))
        assertFalse(providerConfigurationIsValid(name, "", false, true, null))
        assertFalse(CustomProviderNamePolicy.isAllowed(name))
        assertFalse(CustomProviderNamePolicy.isAllowed("  android aicore  "))
    }

    @Test fun historyBudgetReservesOutputBeforeProjection() {
        assertEquals(3840, AICoreProvider.inputBudget(4096, 256))
        assertEquals(768, AICoreProvider.inputBudget(1024, 256))
        assertEquals(3999, AICoreProvider.inputBudget(8192, 1))
        assertEquals(0, AICoreProvider.inputBudget(256, 256))
        assertEquals(0, AICoreProvider.inputBudget(4096, Int.MAX_VALUE))
        assertEquals(0, AICoreProvider.inputBudget(4096, -1))
    }

    @Test fun budgetIncludesOutputAndDeviceLimit() {
        assertTrue(AICoreProvider.fitsBudget(3000, 256, 4096, 4096))
        assertTrue(AICoreProvider.fitsBudget(3840, 256, 4096, 4096))
        assertFalse(AICoreProvider.fitsBudget(3841, 256, 4096, 4096))
        assertFalse(AICoreProvider.fitsBudget(3000, 256, 3200, 4096))
        assertFalse(AICoreProvider.fitsBudget(3000, 256, 4096, 3200))
        assertTrue(AICoreProvider.fitsBudget(3999, 1, 8192, 8192))
        assertFalse(AICoreProvider.fitsBudget(4000, 1, 8192, 8192))
        assertFalse(AICoreProvider.fitsBudget(4095, 1, 8192, 8192))
        assertFalse(AICoreProvider.fitsBudget(4096, 1, 8192, 8192))
        assertFalse(AICoreProvider.fitsBudget(Int.MAX_VALUE, Int.MAX_VALUE, 4096, 4096))
        assertFalse(AICoreProvider.fitsBudget(0, 256, 4096, 4096))
    }

    @Test fun naturalStopOnlyPublishesNonblankText() {
        assertEquals(StreamEvent.TextChunk("OK"), AICoreProvider.terminalEvent(Candidate.FinishReason.STOP, "OK"))
        assertTrue(AICoreProvider.terminalEvent(Candidate.FinishReason.STOP, " ") is StreamEvent.Error)
        assertTrue(AICoreProvider.terminalEvent(null, "partial") is StreamEvent.Error)
        assertTrue(AICoreProvider.terminalEvent(-999, "partial") is StreamEvent.Error)
    }

    @Test fun truncatedOutputIsNeverSuccessful() {
        val result = AICoreProvider.terminalEvent(Candidate.FinishReason.MAX_TOKENS, "partial")
        assertTrue((result as StreamEvent.Error).error is GenerationError.OutputTruncated)
    }
}
