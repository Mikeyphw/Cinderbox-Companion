package com.sdvsync.fileaccess

import org.junit.Assert.*
import org.junit.Test

class SafSaveTreePolicyTest {
    private val provider = "com.android.externalstorage.documents"

    @Test fun exactPrimaryTreeOnly() {
        assertEquals(SafSaveTreePolicy.Destination.CINDERBOX, SafSaveTreePolicy.classify(provider, "primary:StardewValley/desktop/Saves"))
        assertEquals(SafSaveTreePolicy.Destination.OFFICIAL, SafSaveTreePolicy.classify(provider, "primary:Android/data/com.chucklefish.stardewvalley/files/Saves"))
        assertEquals(SafSaveTreePolicy.Destination.STAGING, SafSaveTreePolicy.classify(provider, "primary:Download/com.chucklefish.stardewvalley"))
        assertEquals(SafSaveTreePolicy.Destination.STAGING, SafSaveTreePolicy.classify("other.provider", "primary:StardewValley/desktop/Saves"))
        assertEquals(SafSaveTreePolicy.Destination.STAGING, SafSaveTreePolicy.classify(provider, "primary:StardewValley/desktop"))
        assertEquals(SafSaveTreePolicy.Destination.STAGING, SafSaveTreePolicy.classify(provider, null))
    }

    @Test fun automaticNeverRedirectsToForeignOrStagingTree() {
        assertTrue(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.CINDERBOX, true))
        assertFalse(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.OFFICIAL, true))
        assertFalse(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.CINDERBOX, false))
        assertTrue(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.OFFICIAL, false))
        assertFalse(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.STAGING, true))
        assertFalse(SafSaveTreePolicy.usableAutomatically(SafSaveTreePolicy.Destination.STAGING, false))
    }
}
