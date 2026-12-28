package com.sdvsync.fileaccess

/** Tree classification must not infer an installation from a substring or an arbitrary provider. */
internal object SafSaveTreePolicy {
    enum class Destination { CINDERBOX, OFFICIAL, STAGING }

    fun classify(authority: String?, documentId: String?): Destination {
        if (authority != "com.android.externalstorage.documents") return Destination.STAGING
        return when (documentId) {
            "primary:StardewValley/desktop/Saves" -> Destination.CINDERBOX
            "primary:Android/data/com.chucklefish.stardewvalley/files/Saves" -> Destination.OFFICIAL
            else -> Destination.STAGING
        }
    }

    /** Automatic selection must match the active installation, not a staging or foreign tree. */
    fun usableAutomatically(destination: Destination, cinderbox: Boolean): Boolean =
        destination == if (cinderbox) Destination.CINDERBOX else Destination.OFFICIAL
}
