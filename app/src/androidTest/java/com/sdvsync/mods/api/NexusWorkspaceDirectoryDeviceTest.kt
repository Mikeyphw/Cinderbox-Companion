package com.sdvsync.mods.api

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic provider responses only. No credentials, network or filesystem writes. */
@RunWith(AndroidJUnit4::class)
class NexusWorkspaceDirectoryDeviceTest {
    @Test fun categoriesMustBelongToStardew() {
        val game = JSONObject("""{"domain_name":"stardewvalley","categories":[
            {"category_id":1,"name":"Visuals"},{"category_id":2,"name":"Gameplay"},
            {"category_id":0,"name":"Invalid"}]}""")
        assertEquals(listOf("Gameplay", "Visuals"), parseNexusCategoryDirectory(game))
        game.put("domain_name", "other")
        assertTrue(runCatching { parseNexusCategoryDirectory(game) }.isFailure)
    }

    @Test fun collectionPageUsesRawOffsetAndRejectsForeignOrUnlistedRows() {
        val response = JSONObject("""{"data":{"collectionsV2":{"totalCount":5,"nodes":[
            {"slug":"valid","name":"Valid","summary":"Example","totalDownloads":3,"collectionStatus":"listed",
             "game":{"domainName":"stardewvalley"},"latestPublishedRevision":{"modCount":4}},
            {"slug":"wrong","name":"Other","collectionStatus":"listed","game":{"domainName":"other"},
             "latestPublishedRevision":{"modCount":2}},
            {"slug":"hidden","name":"Hidden","collectionStatus":"unlisted","game":{"domainName":"stardewvalley"},
             "latestPublishedRevision":{"modCount":2}}
        ]}}}""")
        val page = parseNexusCollectionPage(response, 0)
        assertEquals(listOf("valid"), page.cards.map { it.slug })
        assertEquals(3, page.nextOffset)
        assertTrue(page.hasMore)
        assertEquals(4, page.cards.single().modCount)
    }

    @Test fun providerErrorsNeverBecomeSuccessfulEmptyPages() {
        assertTrue(runCatching {
            parseNexusCollectionPage(JSONObject("""{"errors":[{"message":"No access"}]}"""), 0)
        }.isFailure)
    }
}
