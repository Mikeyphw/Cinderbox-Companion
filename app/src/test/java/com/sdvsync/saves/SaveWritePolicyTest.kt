package com.sdvsync.saves

import org.junit.Assert.*
import org.junit.Test

class SaveWritePolicyTest {
    private fun files(vararg entries: Pair<String, String>) = entries.associate { it.first to it.second.toByteArray() }

    @Test fun exactByteEqualityIncludesDestinationOnlyFiles() {
        assertTrue(SaveWritePolicy.sameFiles(files("farm" to "x"), files("farm" to "x")))
        assertFalse(SaveWritePolicy.sameFiles(files("farm" to "x"), files("farm" to "y")))
        assertFalse(SaveWritePolicy.sameFiles(files("farm" to "x"), files("farm" to "x", "extra" to "keep")))
    }

    @Test fun compensationOnlyTouchesKnownPreimagesAndPostimages() {
        val before = files("farm" to "original", "extra" to "keep")
        val incoming = files("farm" to "new", "info" to "added")
        assertTrue(SaveWritePolicy.canCompensate(before, incoming, before + incoming))
        assertTrue(SaveWritePolicy.canCompensate(before, incoming, before))
        assertFalse(SaveWritePolicy.canCompensate(before, incoming, files("farm" to "external", "extra" to "keep")))
        assertFalse(SaveWritePolicy.canCompensate(before, incoming, files("farm" to "new", "extra" to "external")))
        assertFalse(SaveWritePolicy.canCompensate(before, incoming, files("extra" to "keep")))
    }
}
