package com.sdvsync.ui.policy

/** Navigation identifiers only. No service initialization or authorization is performed here. */
enum class Workspace(val title: String, val key: String) {
    LOCAL("Local Mods", "local"),
    DISCOVER("Discover Mods", "discover"),
    STEAM("Steam & Saves", "steam")
}

enum class WorkspaceTab(val workspace: Workspace, val route: String, val title: String) {
    LIBRARY(Workspace.LOCAL, "mods", "Library"),
    PROFILES(Workspace.LOCAL, "work_local_profiles", "Profiles"),
    UPDATES(Workspace.LOCAL, "work_local_updates", "Updates"),
    HEALTH(Workspace.LOCAL, "work_local_health", "Health"),
    MOD_BACKUPS(Workspace.LOCAL, "work_local_backups", "Backups"),
    EXPLORE(Workspace.DISCOVER, "work_discover_explore", "Explore"),
    SEARCH(Workspace.DISCOVER, "work_discover_search", "Search"),
    CATEGORIES(Workspace.DISCOVER, "work_discover_categories", "Categories"),
    COLLECTIONS(Workspace.DISCOVER, "work_discover_collections", "Collections"),
    SAVED(Workspace.DISCOVER, "work_discover_saved", "Saved"),
    SAVES(Workspace.STEAM, "saves", "Saves"),
    CLOUD(Workspace.STEAM, "work_steam_cloud", "Cloud"),
    SAVE_BACKUPS(Workspace.STEAM, "work_steam_backups", "Backups"),
    GAME_FILES(Workspace.STEAM, "game_download", "Game files"),
    ACCOUNT(Workspace.STEAM, "work_steam_account", "Account");

    val testTag: String get() = "cbwork01.tab.${name.lowercase(java.util.Locale.ROOT)}"
}

object WorkspaceNavigationPolicy {
    const val OVERVIEW = "home"
    const val SETTINGS = "settings"
    fun tabs(workspace: Workspace): List<WorkspaceTab> = WorkspaceTab.entries.filter { it.workspace == workspace }
    fun defaultTab(workspace: Workspace): WorkspaceTab = tabs(workspace).first()
    fun tabForRoute(route: String?): WorkspaceTab? = WorkspaceTab.entries.firstOrNull { it.route == route }
    fun rememberedTab(workspace: Workspace, route: String?): WorkspaceTab =
        tabForRoute(route)?.takeIf { it.workspace == workspace } ?: defaultTab(workspace)
    /** Old parent requests continue to work. No arbitrary route may be supplied here. */
    fun primaryRoute(route: String?): String? = when (route) {
        "discover" -> WorkspaceTab.EXPLORE.route
        OVERVIEW, SETTINGS -> route
        else -> tabForRoute(route)?.route
    }
}
