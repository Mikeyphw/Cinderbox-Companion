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
        OVERVIEW, SETTINGS, PrimaryNavigationPolicy.CONSOLE -> route
        else -> tabForRoute(route)?.route
    }
}

/** Visible destinations are independent of the legacy route grouping. */
enum class PrimaryDestination(val title: String, val route: String, val testTag: String) {
    GAME("Game", WorkspaceTab.GAME_FILES.route, WorkspaceTab.GAME_FILES.testTag),
    MODS("Mods", WorkspaceTab.LIBRARY.route, WorkspaceTab.LIBRARY.testTag),
    DISCOVER("Discover", WorkspaceTab.EXPLORE.route, WorkspaceTab.EXPLORE.testTag),
    SAVES("Saves", WorkspaceTab.SAVES.route, WorkspaceTab.SAVES.testTag),
    CONSOLE("Console", "smapi_console", "cbfinal.console")
}

object PrimaryNavigationPolicy {
    const val CONSOLE = "smapi_console"

    /** Every legacy destination has exactly one owner; Settings/Overview are overlays. */
    fun owner(route: String?): PrimaryDestination? = when (WorkspaceNavigationPolicy.tabForRoute(route)) {
        WorkspaceTab.GAME_FILES, WorkspaceTab.ACCOUNT -> PrimaryDestination.GAME
        WorkspaceTab.LIBRARY, WorkspaceTab.PROFILES, WorkspaceTab.UPDATES,
        WorkspaceTab.HEALTH, WorkspaceTab.MOD_BACKUPS -> PrimaryDestination.MODS
        WorkspaceTab.EXPLORE, WorkspaceTab.SEARCH, WorkspaceTab.CATEGORIES,
        WorkspaceTab.COLLECTIONS, WorkspaceTab.SAVED -> PrimaryDestination.DISCOVER
        WorkspaceTab.SAVES, WorkspaceTab.CLOUD, WorkspaceTab.SAVE_BACKUPS -> PrimaryDestination.SAVES
        null -> if (route == CONSOLE) PrimaryDestination.CONSOLE else null
    }

    fun tools(destination: PrimaryDestination): List<WorkspaceTab> =
        WorkspaceTab.entries.filter { owner(it.route) == destination && it.route != destination.route }

    /** Retain the v1 active route if still supported; never restore an overlay or arbitrary route. */
    fun startupRoute(remembered: String?): String =
        remembered?.takeIf { owner(it) != null } ?: PrimaryDestination.MODS.route

    /** Five icon targets fit at 240dp. Smaller windows alone require a second row. */
    fun columns(widthDp: Float): Int = if (widthDp >= 240f) 5 else 3
}
