package com.pulsetube.core.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EngineReadinessGateTest {
    @Test
    fun failedOptionalEngineDoesNotBlockIndependentEngine() = runBlocking {
        val ytDlp = EngineReadinessGate(MediaEngineId.YT_DLP)
        val ffmpeg = EngineReadinessGate(MediaEngineId.LEGACY_FFMPEG)

        assertThrows(EngineFailure::class.java) {
            runBlocking { ffmpeg.await { throw IllegalStateException("synthetic failure") } }
        }
        ytDlp.await { }

        assertEquals(EngineState.FAILED, ffmpeg.state.value)
        assertEquals(EngineState.READY, ytDlp.state.value)
    }

    @Test
    fun successfulInitializationRunsOnlyOnce() = runBlocking {
        val gate = EngineReadinessGate(MediaEngineId.YT_DLP)
        var count = 0
        gate.await { count++ }
        gate.await { count++ }
        assertEquals(1, count)
    }
}
