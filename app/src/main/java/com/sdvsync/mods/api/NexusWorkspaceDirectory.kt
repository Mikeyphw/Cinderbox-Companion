package com.sdvsync.mods.api

import org.json.JSONObject

data class NexusCollectionCard(val slug: String, val name: String, val summary: String,
                               val downloads: Int, val modCount: Int?)
data class NexusCollectionPage(val cards: List<NexusCollectionCard>, val total: Int,
                               val nextOffset: Int, val hasMore: Boolean)

private const val GAME = "stardewvalley"
private const val COLLECTION_PAGE_SIZE = 20
private val slugPattern = Regex("[a-zA-Z0-9_-]{1,80}")

/** Construct from validated identifiers only, never open a provider-supplied arbitrary URL. */
fun nexusCollectionUrl(slug: String): String? = slug.takeIf { slugPattern.matches(it) }
    ?.let { "https://www.nexusmods.com/games/$GAME/collections/$it" }

internal fun parseNexusCategoryDirectory(game: JSONObject): List<String> {
    require(game.optString("domain_name") == GAME) { "Category response for another game" }
    val categories = requireNotNull(game.optJSONArray("categories")) { "No game category directory" }
    require(categories.length() in 1..1000) { "Invalid category directory size" }
    val names = (0 until categories.length()).mapNotNull { index ->
        val item = categories.optJSONObject(index) ?: return@mapNotNull null
        if (NexusProviderIntegrity.positiveId(item.opt("category_id")) == null) return@mapNotNull null
        (item.opt("name") as? String)?.trim()?.takeIf { it.isNotBlank() && it.length <= 64 && it.none { ch -> ch.isISOControl() } }
    }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
    require(names.isNotEmpty()) { "No usable Nexus categories" }
    return names
}

/** See https://graphql.nexusmods.com/ — collectionsV2 and CollectionsSearchFilter. */
internal fun createNexusCollectionOperation(offset: Int): NexusSearchOperation {
    require(offset in 0..100_000)
    return NexusSearchOperation(
        document = """
            query CinderboxCollections(${'$'}filter: CollectionsSearchFilter!, ${'$'}offset: Int!) {
              collectionsV2(filter: ${'$'}filter, offset: ${'$'}offset, count: $COLLECTION_PAGE_SIZE) {
                nodes {
                  slug name summary totalDownloads collectionStatus
                  game { domainName }
                  latestPublishedRevision { modCount }
                }
                totalCount
              }
            }
        """.trimIndent(),
        variables = mapOf(
            "offset" to offset,
            "filter" to mapOf("op" to "AND", "filter" to listOf(
                mapOf("gameDomain" to listOf(mapOf("value" to GAME, "op" to "EQUALS"))),
                mapOf("collectionStatus" to listOf(mapOf("value" to "listed", "op" to "EQUALS")))
            ))
        )
    )
}

internal fun parseNexusCollectionPage(response: JSONObject, offset: Int): NexusCollectionPage {
    require(offset in 0..100_000)
    require((response.optJSONArray("errors")?.length() ?: 0) == 0) { "Nexus collections query failed" }
    val page = requireNotNull(response.optJSONObject("data")?.optJSONObject("collectionsV2")) { "Missing collection data" }
    val nodes = requireNotNull(page.optJSONArray("nodes")) { "Missing collections page" }
    val total = requireNotNull(NexusProviderIntegrity.totalCount(page.opt("totalCount"))) { "Invalid collection count" }
    require(nodes.length() <= COLLECTION_PAGE_SIZE && (total != 0 || nodes.length() == 0)) { "Invalid collection page" }
    val cards = (0 until nodes.length()).mapNotNull { index ->
        val node = nodes.optJSONObject(index) ?: return@mapNotNull null
        if (node.optJSONObject("game")?.optString("domainName") != GAME ||
            node.optString("collectionStatus") != "listed") return@mapNotNull null
        val slug = node.optString("slug")
        if (nexusCollectionUrl(slug) == null) return@mapNotNull null
        val revision = node.optJSONObject("latestPublishedRevision") ?: return@mapNotNull null
        val name = NexR2Display.text(node.optString("name"), 120)
        if (name.isBlank()) return@mapNotNull null
        NexusCollectionCard(slug, name, NexR2Display.text(node.optString("summary"), 300),
            node.optInt("totalDownloads", 0).coerceAtLeast(0),
            NexusProviderIntegrity.totalCount(revision.opt("modCount")))
    }.distinctBy { it.slug }
    val next = offset + nodes.length()
    return NexusCollectionPage(cards, total, next, nodes.length() > 0 && next < total && next <= 100_000)
}
