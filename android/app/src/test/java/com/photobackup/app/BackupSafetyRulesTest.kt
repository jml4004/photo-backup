package com.photobackup.app

import com.photobackup.app.data.repository.BackupSafetyRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSafetyRulesTest {

    private val validSha = "a".repeat(64)

    @Test
    fun skipsHiddenTempAndPartFiles() {
        assertTrue(BackupSafetyRules.shouldSkipFilename(".trashed-1234-IMG.jpg"))
        assertTrue(BackupSafetyRules.shouldSkipFilename(".pending-999.mp4"))
        assertTrue(BackupSafetyRules.shouldSkipFilename("draft.tmp"))
        assertTrue(BackupSafetyRules.shouldSkipFilename("upload.PART"))
        assertFalse(BackupSafetyRules.shouldSkipFilename("IMG_20260101.jpg"))
        assertFalse(BackupSafetyRules.shouldSkipFilename("invoice.pdf"))
    }

    @Test
    fun buildsCleanRelativePaths() {
        assertEquals("IMG_001.jpg", BackupSafetyRules.buildRelativePath("", "IMG_001.jpg"))
        assertEquals("Trips/2026/IMG_001.jpg", BackupSafetyRules.buildRelativePath("/Trips/2026/", "/IMG_001.jpg"))
    }

    @Test
    fun deletionGateRequiresAllSafetyConditions() {
        assertTrue(
            BackupSafetyRules.canSafelyDeleteLocalFile(
                deleteAfterBackupEnabled = true,
                serverVerified = true,
                serverSafeToDelete = true,
                localSha256 = validSha,
                serverSha256 = validSha.uppercase(),
            )
        )
        // Must NOT delete if feature toggle is off
        assertFalse(
            BackupSafetyRules.canSafelyDeleteLocalFile(
                deleteAfterBackupEnabled = false,
                serverVerified = true,
                serverSafeToDelete = true,
                localSha256 = validSha,
                serverSha256 = validSha,
            )
        )
        // Must NOT delete if server did not verify or approve deletion
        assertFalse(
            BackupSafetyRules.canSafelyDeleteLocalFile(
                deleteAfterBackupEnabled = true,
                serverVerified = false,
                serverSafeToDelete = true,
                localSha256 = validSha,
                serverSha256 = validSha,
            )
        )
        assertFalse(
            BackupSafetyRules.canSafelyDeleteLocalFile(
                deleteAfterBackupEnabled = true,
                serverVerified = true,
                serverSafeToDelete = false,
                localSha256 = validSha,
                serverSha256 = validSha,
            )
        )
        // Must NOT delete if SHA-256 differs
        assertFalse(
            BackupSafetyRules.canSafelyDeleteLocalFile(
                deleteAfterBackupEnabled = true,
                serverVerified = true,
                serverSafeToDelete = true,
                localSha256 = validSha,
                serverSha256 = "b".repeat(64),
            )
        )
    }

    @Test
    fun resolvesExternalStorageSafDocumentIdsSafely() {
        assertEquals(
            "/storage/emulated/0/DCIM/Camera/IMG_001.jpg",
            BackupSafetyRules.resolveExternalStoragePath(
                "primary:DCIM/Camera/IMG_001.jpg",
                "/storage/emulated/0",
            ),
        )
        assertEquals(
            "/storage/emulated/0/Documents/Receipts/inv.pdf",
            BackupSafetyRules.resolveExternalStoragePath(
                "home:Receipts/inv.pdf",
                "/storage/emulated/0",
            ),
        )
        assertEquals(
            "/storage/1234-5678/DCIM/Photo.jpg",
            BackupSafetyRules.resolveExternalStoragePath(
                "1234-5678:DCIM/Photo.jpg",
                "/storage/emulated/0",
            ),
        )
        assertNull(
            BackupSafetyRules.resolveExternalStoragePath(
                "primary:../secret.txt",
                "/storage/emulated/0",
            ),
        )
        assertNull(
            BackupSafetyRules.resolveExternalStoragePath(
                "invalid_no_colon",
                "/storage/emulated/0",
            ),
        )
    }
}
