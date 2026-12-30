package com.sdvsync.console

import org.junit.Assert.*
import org.junit.Test

class CompleteConsoleLogTest {
    private val original = ByteArray(1000) { (it % 251).toByte() }
    private val observed = LogWindow("Desktop ErrorLogs", "1:2", 10,
        original.size.toLong(), 900, original.copyOf(512), original.copyOfRange(900, 1000))
    private fun snapshot(bytes: ByteArray = original, identity: String = "1:2", source: String = observed.source) =
        CompleteConsoleLog(source, identity, bytes)

    @Test fun allowsExactFileAndAppend() {
        assertArrayEquals(original, snapshot().verifiedBytes(observed))
        val appended = original + byteArrayOf(1, 2)
        assertArrayEquals(appended, snapshot(appended).verifiedBytes(observed))
    }

    @Test fun refusesReplacementTruncationAndWitnessRewrite() {
        val changedPrefix = original.copyOf().apply { this[0] = 42 }
        val changedTail = original.copyOf().apply { this[999] = 42 }
        for (candidate in listOf(snapshot(identity = "1:3"), snapshot(source = "Crash"),
            snapshot(original.copyOf(999)), snapshot(changedPrefix), snapshot(changedTail))) {
            assertTrue(runCatching { candidate.verifiedBytes(observed) }.isFailure)
        }
    }

    @Test fun confirmationPinsProviderUriKindAndSession() {
        val selection = ConsoleSelection(ConsoleMode.AUTO)
        val observation = ConsoleObservation(observed, "Direct")
        val target = ConsoleUploadTarget(selection, observation, "session")
        assertTrue(target.sameSource(target.copy(observation = observation.copy(log = observed.copy(modifiedMs = 20)))))
        assertFalse(target.sameSource(null))
        assertFalse(target.sameSource(target.copy(sessionId = "next")))
        assertFalse(target.sameSource(target.copy(selection = selection.copy(kind = ConsoleLogKind.CRASH))))
        assertFalse(target.sameSource(target.copy(observation = observation.copy(provider = "Root"))))
        assertFalse(target.sameSource(target.copy(observation = observation.copy(documentUri = "other"))))
        assertFalse(target.sameSource(target.copy(observation = observation.copy(log = observed.copy(identity = "1:3")))))
    }
}
