package com.newoether.agora.automation

import org.junit.Assert.*
import org.junit.Test

class GminiLoopProtocolTest {
    private val initial = GminiLoopProtocol.State("Improve one test")
    private val interval = 600_000L

    @Test fun stateSurvivesRoundTripAndGoalCannotChange() {
        val reply = """{"checkpoint":"inspected","next":"write test","again":true}"""
        val result = GminiLoopProtocol.advance(initial, reply, interval)
        assertEquals(initial.goal, result.state.goal)
        assertEquals("inspected", result.state.checkpoint)
        assertEquals(result.state, GminiLoopProtocol.decode(GminiLoopProtocol.encode(result.state)))
        assertEquals(LoopPolicy.MIN_INTERVAL_MS, result.delayMs)
    }

    @Test fun burstStopsAfterThreeShortFollowups() {
        var state = initial
        for (i in 1..4) {
            val next = GminiLoopProtocol.advance(state, """{"checkpoint":"ok","next":"step $i","again":true}""", interval)
            assertEquals(if (i <= 3) LoopPolicy.MIN_INTERVAL_MS else interval, next.delayMs)
            state = next.state
        }
        assertEquals(0, state.burst)
    }

    @Test fun invalidOrRepeatedOutputDoesNotAccelerate() {
        val state = initial.copy(checkpoint = "known", next = "same", burst = 2)
        for (invalid in listOf(null, "not json", """{"checkpoint":"x","next":"x","again":true,"goal":"replace"}""",
            """{"checkpoint":"${"я".repeat(385)}","next":"x","again":true}""")) {
            val result = GminiLoopProtocol.advance(state, invalid, interval)
            assertEquals(state.copy(burst = 0), result.state)
            assertEquals(interval, result.delayMs)
        }
        val repeated = GminiLoopProtocol.advance(state, """{"checkpoint":"ok","next":"same","again":true}""", interval)
        assertEquals(interval, repeated.delayMs)
        assertNull(GminiLoopProtocol.decode("Continue."))
        assertNull(GminiLoopProtocol.decode(GminiLoopProtocol.PREFIX + """{"goal":""}"""))
    }
}
