package com.sdvsync.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import com.sdvsync.ui.viewmodels.ModManagerState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdvsync.mods.ModDownloadRecord
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic fixture: no Nexus requests and no access to real game Mods. */
@RunWith(AndroidJUnit4::class)
class CbNx02DownloadsUiDeviceTest {
    @get:Rule val rule = createComposeRule()

    private fun record(status: String, received: Long = 0, total: Long = 0) = ModDownloadRecord(
        id = "fixture", name = "Synthetic Stardew Mod", source = "nexus",
        modId = "50535", fileId = "178239", status = status,
        received = received, total = total, createdAt = 1, updatedAt = 2,
        detail = "Synthetic offline data"
    )

    @Test fun exactFileReviewCardOpensRealReviewRoute() {
        var reviewed = 0
        var opened = ""
        var openedFile = ""
        rule.setContent { MaterialTheme {
            DownloadRecordCard(record("REVIEW_REQUIRED"),
                onReview = { reviewed++ }, onOpenMod = {}, onCancel = {},
                onOpenExactFile = { mod, file -> opened = mod; openedFile = file })
        } }
        rule.onNodeWithText("Synthetic Stardew Mod").assertExists()
        rule.onNodeWithText("nexus · Mod 50535 · File 178239").assertExists()
        rule.onNodeWithTag("cbnx02.downloads.review-item").performClick()
        assertEquals(1, reviewed)
        rule.onNodeWithTag("cbfinal09.downloads.job-menu").performClick()
        rule.onNodeWithTag("cbfinal09.downloads.open-file").performClick()
        assertEquals("50535", opened)
        assertEquals("178239", openedFile)
    }

    @Test fun backlogCardCannotApproveDifferentFile() {
        var accidentallyApproved = 0
        rule.setContent { MaterialTheme {
            DownloadRecordCard(record("REVIEW_REQUIRED"),
                onReview = { accidentallyApproved++ }, onOpenMod = {}, onCancel = {},
                isReviewHead = false, fromNotification = true)
        } }
        rule.onNodeWithText("Waiting for earlier archives").assertExists()
        rule.onNodeWithText("Opened from notification").assertExists()
        rule.onNodeWithTag("cbnx02.downloads.review-item").assertDoesNotExist()
        assertEquals(0, accidentallyApproved)
    }

    @Test fun exactJobEvidenceButtonCannotStartInstallOrOpenWrongMod() {
        var inspected = 0
        var reviewed = 0
        var opened = 0
        rule.setContent { MaterialTheme {
            DownloadRecordCard(record("INSTALLED"),
                onReview = { reviewed++ }, onOpenMod = { opened++ }, onCancel = {},
                onInspectEvidence = { inspected++ })
        } }
        rule.onNodeWithTag("cbfinal09.downloads.job-menu").performClick()
        rule.onNodeWithTag("cbnx05.evidence.open").performClick()
        assertEquals(1, inspected)
        assertEquals(0, reviewed)
        assertEquals(0, opened)
    }

    @Test fun activeCardShowsBytesAndExplicitCancelAllAction() {
        var cancellations = 0
        rule.setContent { MaterialTheme {
            DownloadRecordCard(record("DOWNLOADING", 4096, 8192),
                onReview = {}, onOpenMod = {}, onCancel = { cancellations++ })
        } }
        rule.onNodeWithText("4 / 8 KiB").assertExists()
        rule.onNodeWithTag("cbfinal09.downloads.job-menu").performClick()
        rule.onNodeWithText("Cancel all transfers").performClick()
        assertEquals(0, cancellations)
        rule.onNodeWithTag("cbfinal09.cancel-all-confirm").performClick()
        assertEquals(1, cancellations)
    }
    @Test fun invalidPreviewHasVisibleErrorAndExactDiscardAction() {
        var discarded = 0
        var installed = 0
        var diagnosed = 0
        rule.setContent { MaterialTheme {
            ModArchiveReviewDialog(
                state = ModManagerState(hasPendingReview = true, pendingReceiptReady = true,
                    pendingLabel = "Broken archive", pendingReviewError = "Invalid installed manifest: Content/X/manifest.json"),
                matchesHead = true, onClose = {}, onRefresh = {},
                onInstall = { installed++ }, onDiscard = { discarded++ },
                onMode = { _, _ -> }, onCategory = {}, onBatchPolicy = { _, _, _ -> },
                onHealth = { diagnosed++ })
        } }
        rule.onNodeWithTag("cbreview.error").assertExists()
        rule.onNodeWithTag("cbmod08.review-health").assertIsEnabled().performClick()
        assertEquals(1, diagnosed)
        rule.onNodeWithTag("cbreview.install").assertIsNotEnabled()
        rule.onNodeWithTag("cbreview.discard").assertIsEnabled().performClick()
        assertEquals(0, discarded)
        rule.onNodeWithTag("cbreview.discard-confirm").performClick()
        assertEquals(1, discarded)
        assertEquals(0, installed)
    }

    @Test fun preparingReviewIsNotShownAsInvalidAndActionsStayDisabled() {
        rule.setContent { MaterialTheme {
            ModArchiveReviewDialog(
                state = ModManagerState(hasPendingReview = true, pendingReceiptReady = true,
                    pendingLabel = "Preparing archive", isPreparingReview = true),
                matchesHead = true, onClose = {}, onRefresh = {}, onInstall = {}, onDiscard = {},
                onMode = { _, _ -> }, onCategory = {}, onBatchPolicy = { _, _, _ -> })
        } }
        rule.onNodeWithTag("cbreview.loading").assertExists()
        rule.onNodeWithTag("cbreview.error").assertDoesNotExist()
        rule.onNodeWithTag("cbreview.install").assertIsNotEnabled()
        rule.onNodeWithTag("cbreview.discard").assertIsNotEnabled()
    }
}
