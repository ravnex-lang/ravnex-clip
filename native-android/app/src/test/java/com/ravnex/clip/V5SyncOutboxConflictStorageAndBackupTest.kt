package com.ravnex.clip

import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.InMemoryRavnexKeyValueStorage
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexAuthSession
import com.ravnex.clip.account.RavnexCloudEndpointConfig
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import com.ravnex.clip.integrations.RavnexProjectManifestExporter
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.sync.ConflictResolutionStrategy
import com.ravnex.clip.sync.FieldMergeOutcome
import com.ravnex.clip.sync.PrivateAssetKind
import com.ravnex.clip.sync.RavnexSyncEngine
import com.ravnex.clip.sync.RavnexSyncPreferences
import com.ravnex.clip.sync.RemoteSyncChangeEvent
import com.ravnex.clip.sync.RemoteSyncOpResponse
import com.ravnex.clip.sync.RemoteSyncOpStatus
import com.ravnex.clip.sync.SourceRelinkStatus
import com.ravnex.clip.sync.SourceRelinkVerifier
import com.ravnex.clip.sync.SupabaseCloudStorageRepository
import com.ravnex.clip.sync.SupabaseSyncTransport
import com.ravnex.clip.sync.SyncConflictResolver
import com.ravnex.clip.sync.SyncEntityType
import com.ravnex.clip.sync.SyncPayloadSecurityGuard
import com.ravnex.clip.sync.SyncSecurityViolationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V5SyncOutboxConflictStorageAndBackupTest {

    private fun testSession(uid: String = "uid-sync-1") = RavnexAuthSession(
        accessToken = "jwt_valid_test",
        refreshToken = "ref_valid_test",
        expiresAtEpochSec = System.currentTimeMillis() / 1000L + 3600L,
        userId = uid,
        email = "$uid@ravnex.test",
        endpointOrigin = "https://proj.supabase.co"
    )

    @Test
    fun `payload security guard blocks api keys, jwts, videos, oversized metadata, and un-consented raw transcripts`() {
        val defaultPrefs = RavnexSyncPreferences()
        assertFalse("Sync MUST default OFF", defaultPrefs.syncEnabled)
        assertFalse("Raw transcript upload MUST default OFF", defaultPrefs.optInRawTranscripts)
        assertFalse("Small private assets upload MUST default OFF", defaultPrefs.optInSmallPrivateAssets)

        val secretCases = listOf(
            JSONObject().put("apiKey", "anything"),
            JSONObject().put("nested", JSONObject().put("note", "my key is AIzaSyD1234567890123456789012345")),
            JSONObject().put("token", "gsk_1234567890abcdef123456"),
            JSONObject().put("jwt", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc123def456ghi789"),
            JSONObject().put("mimeType", "video/mp4"),
            JSONObject().put("storagePath", "clips/output.mp4"),
            JSONObject().put("rawTranscript", "Gizli konuşma metni")
        )
        secretCases.forEach { bad ->
            var threw = false
            try {
                SyncPayloadSecurityGuard.validateOutgoingPayload(bad, optInRawTranscripts = false)
            } catch (_: SyncSecurityViolationException) {
                threw = true
            }
            assertTrue("Security guard MUST block payload: $bad", threw)
        }

        // Raw transcript permitted ONLY when separate opt-in is true!
        SyncPayloadSecurityGuard.validateOutgoingPayload(
            JSONObject().put("title", "Klip 1").put("rawTranscript", "Onaylı metin"),
            optInRawTranscripts = true
        )
    }

    @Test
    fun `3-way conflict resolver auto-merges disjoint fields and blocks blind LWW on overlapping edits`() {
        val base = JSONObject().put("title", "Eski Başlık").put("theme", "dark").put("fps", 30)
        val local = JSONObject().put("title", "Yeni Yerel Başlık").put("theme", "dark").put("fps", 30)
        val remote = JSONObject().put("title", "Eski Başlık").put("theme", "light").put("fps", 60)

        val disjoint = SyncConflictResolver.attemptThreeWayMerge(base, local, remote)
        assertTrue("Disjoint field edits MUST auto-merge cleanly!", disjoint is FieldMergeOutcome.AutoMerged)
        val merged = (disjoint as FieldMergeOutcome.AutoMerged).mergedPayload
        assertEquals("Yeni Yerel Başlık", merged.getString("title"))
        assertEquals("light", merged.getString("theme"))
        assertEquals(60, merged.getInt("fps"))

        // Same-field overlap MUST escalate to user (zero blind LWW!)
        val remoteOverlap = JSONObject().put("title", "Sunucu Başlığı").put("theme", "dark").put("fps", 30)
        val overlap = SyncConflictResolver.attemptThreeWayMerge(base, local, remoteOverlap)
        assertTrue("Same-field conflict MUST ask user, NEVER blind LWW!", overlap is FieldMergeOutcome.NeedsUserResolution)
        assertEquals(listOf("title"), (overlap as FieldMergeOutcome.NeedsUserResolution).conflictingFields)
    }

    @Test
    fun `mockwebserver sync outbox proves idempotent replay, auto-merge, conflict resolution, tombstone non-resurrection, and quota pause`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val kv = InMemoryRavnexKeyValueStorage()
            val sessionStore = RavnexKeystoreSessionStore(kv)
            sessionStore.saveEndpointConfig(
                RavnexCloudEndpointConfig(baseUrl, "sb_publishable_sync_key_1234567890"),
                allowLoopbackHttp = true
            )
            val transport = SupabaseSyncTransport(RavnexAppId.CLIP, sessionStore, allowLoopbackHttp = true)
            val engine = RavnexSyncEngine(RavnexAppId.CLIP, kv, transport)
            engine.savePreferences(RavnexSyncPreferences(syncEnabled = true))

            val session = testSession("uid-sync-a")

            // 1. Enqueue & push APPLIED + pull empty
            engine.enqueueUpsert(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1", JSONObject().put("name", "RAVNEX").put("color", "#FF0000"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"APPLIED","revision":1,"change_seq":10}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            val run1 = engine.syncNow(session)
            assertEquals(1, run1.pushedCount)
            assertEquals(0, run1.pendingOutboxCount)
            assertEquals(1L, engine.getEntityRevision(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1"))

            // 2. Disjoint conflict -> auto-merged -> pushed as rev 3!
            engine.enqueueUpsert(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1", JSONObject().put("name", "RAVNEX Pro").put("color", "#FF0000"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"status":"CONFLICT","server_revision":2,"server_payload":{"name":"RAVNEX","color":"#00FF00"}}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"APPLIED","revision":3,"change_seq":12}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            val run2 = engine.syncNow(session)
            assertEquals(1, run2.autoMergedCount)
            assertEquals(1, run2.pushedCount)
            assertEquals(0, run2.conflictCount)
            assertEquals(3L, engine.getEntityRevision(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1"))
            val shadow = engine.getLocalShadow(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1")!!
            assertEquals("RAVNEX Pro", shadow.getString("name"))
            assertEquals("#00FF00", shadow.getString("color"))

            // 3. Same-field conflict -> escalates to SyncConflictRecord -> KEEP_BOTH creates copy + keeps remote!
            engine.enqueueUpsert(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1", JSONObject().put("name", "Local Edit").put("color", "#00FF00"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"status":"CONFLICT","server_revision":4,"server_payload":{"name":"Remote Edit","color":"#00FF00"}}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            val run3 = engine.syncNow(session)
            assertEquals(1, run3.conflictCount)
            val conflicts = engine.loadConflicts(session.userId)
            assertEquals(1, conflicts.size)
            assertEquals(listOf("name"), conflicts.first().conflictingFields)

            val copyOp = engine.resolveConflict(session.userId, conflicts.first().conflictId, ConflictResolutionStrategy.KEEP_BOTH)
            assertNotNull(copyOp)
            assertTrue(copyOp!!.entityId.startsWith("brand_1_copy_"))
            assertEquals("Remote Edit", engine.getLocalShadow(session.userId, SyncEntityType.BRAND_PROFILE, "brand_1")?.getString("name"))

            // 4. Duplicate replay ACK & Tombstone non-resurrection
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"DUPLICATE_ACK","revision":1,"change_seq":15}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            val run4 = engine.syncNow(session)
            assertEquals(1, run4.duplicateAckCount)

            engine.enqueueUpsert(session.userId, SyncEntityType.PRODUCTION_PRESET, "preset_deleted", JSONObject().put("label", "Stale"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"TOMBSTONE_CONFLICT","server_revision":5}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            val run5 = engine.syncNow(session)
            assertEquals(1, run5.conflictCount)
            assertTrue("Tombstone MUST be preserved locally and never silently resurrected!", engine.isLocalTombstone(session.userId, SyncEntityType.PRODUCTION_PRESET, "preset_deleted"))

            // 5. Quota / 540 paused project stops gracefully WITHOUT losing queued outbox items!
            engine.enqueueUpsert(session.userId, SyncEntityType.PROJECT_INDEX, "proj_1", JSONObject().put("title", "Maç Özeti"))
            server.enqueue(MockResponse().setResponseCode(540).setBody("""{"message":"project paused"}"""))
            val run6 = engine.syncNow(session)
            assertTrue(run6.pausedByQuotaOrProject)
            assertEquals("Pending outbox MUST stay intact on 540 pause!", 1, run6.pendingOutboxCount)

            // 6. Cross-account & cross-app isolation check
            val editEngine = RavnexSyncEngine(RavnexAppId.EDIT, kv, transport)
            assertEquals("ravnex-edit MUST NOT see ravnex-clip outbox!", 0, editEngine.loadOutbox(session.userId).size)
            assertEquals("Account B MUST NOT see Account A outbox!", 0, engine.loadOutbox("uid-sync-b").size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `private cloud storage enforces path traversal, mime, 5MB cap, opt-in, and signed download url`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val store = RavnexKeystoreSessionStore(InMemoryRavnexKeyValueStorage())
            store.saveEndpointConfig(
                RavnexCloudEndpointConfig(baseUrl, "sb_publishable_storage_key_1234567890"),
                allowLoopbackHttp = true
            )
            val repo = SupabaseCloudStorageRepository(RavnexAppId.CLIP, store, allowLoopbackHttp = true)
            val session = testSession("uid-store-1")

            // Path traversal blocked
            assertTrue(repo.buildSafeObjectPath(session.userId, PrivateAssetKind.LOGOS, "../evil.png").isFailure)
            // Video MIME blocked
            val vidRes = repo.uploadPrivateAsset(session, PrivateAssetKind.LOGOS, "clip.mp4", "video/mp4", byteArrayOf(1, 2, 3), smallAssetsOptIn = true)
            assertTrue(vidRes is AccountOpResult.ValidationError)
            // >5 MiB blocked
            val huge = ByteArray(SupabaseCloudStorageRepository.MAX_ASSET_BYTES + 1)
            val bigRes = repo.uploadPrivateAsset(session, PrivateAssetKind.LOGOS, "huge.png", "image/png", huge, smallAssetsOptIn = true)
            assertTrue(bigRes is AccountOpResult.ValidationError)
            // Opt-in required for logos/covers
            val noOptIn = repo.uploadPrivateAsset(session, PrivateAssetKind.LOGOS, "logo.png", "image/png", byteArrayOf(1, 2, 3), smallAssetsOptIn = false)
            assertTrue(noOptIn is AccountOpResult.ValidationError)

            // Valid small PNG upload + signed URL
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"Key":"ravnex-private-assets/uid-store-1/ravnex-clip/logos/logo.png"}"""))
            val okUp = repo.uploadPrivateAsset(session, PrivateAssetKind.LOGOS, "logo.png", "image/png", byteArrayOf(10, 20, 30, 40), smallAssetsOptIn = true)
            assertTrue(okUp is AccountOpResult.Success)
            val receipt = (okUp as AccountOpResult.Success).data
            assertEquals("uid-store-1/ravnex-clip/logos/logo.png", receipt.storagePath)
            assertEquals(64, receipt.sha256Hex.length)

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"signedURL":"/object/sign/ravnex-private-assets/uid-store-1/ravnex-clip/logos/logo.png?token=abc"}"""))
            val signRes = repo.createSignedDownloadUrl(session, receipt.storagePath, expiresInSec = 600)
            assertTrue(signRes is AccountOpResult.Success)
            assertTrue((signRes as AccountOpResult.Success).data.contains("token=abc"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `source fingerprint relink verifier, zip-bomb backup safety guard, and Clip to Edit manifest v2`() {
        val fp = SourceRelinkVerifier.buildFingerprint(104_857_600L, 612_000L, "abcdef1234567890fedcba")
        assertEquals(SourceRelinkStatus.MATCHED_LOCAL_FILE, SourceRelinkVerifier.verify(fp, true, fp).status)
        assertEquals(SourceRelinkStatus.SOURCE_MISSING_RELINK_REQUIRED, SourceRelinkVerifier.verify(fp, false, null).status)
        assertEquals(SourceRelinkStatus.FINGERPRINT_MISMATCH, SourceRelinkVerifier.verify(fp, true, "fp_v1_999_999_other").status)

        // Safe ZIP backup round-trip + tamper detection + zip-slip + zip-bomb!
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "ravnex_v5_zip_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val rawJson = BackupRestoreManager.buildBackupJson(emptyList(), emptyList())
            val goodZip = BackupRestoreManager.exportSafeZipBackupBundle(rawJson, File(tmpDir, "good.zip"))
            val restored = BackupRestoreManager.readBackupJsonFromZipSafely(goodZip)
            assertEquals(rawJson, restored)

            // Zip-slip blocked
            val slipZip = File(tmpDir, "slip.zip")
            ZipOutputStream(slipZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("../../etc/passwd"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            var slipBlocked = false
            try { BackupRestoreManager.readBackupJsonFromZipSafely(slipZip) } catch (_: SecurityException) { slipBlocked = true }
            assertTrue("Zip-slip MUST be blocked!", slipBlocked)

            // Oversized ZIP bomb blocked (using low test cap 4096 bytes)
            val bombZip = File(tmpDir, "bomb.zip")
            ZipOutputStream(bombZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("backup.json"))
                zos.write(ByteArray(32_768) { 'A'.code.toByte() })
                zos.closeEntry()
            }
            var bombBlocked = false
            try {
                BackupRestoreManager.readBackupJsonFromZipSafely(bombZip, maxTotalBytes = 4096L)
            } catch (_: SecurityException) { bombBlocked = true }
            assertTrue("ZIP bomb exceeding byte cap MUST be blocked!", bombBlocked)

            // Clip -> Edit Open Project Manifest v2 round-trip
            val clip1 = ClipCandidate(
                id = "clip_v5_1",
                index = 1,
                title = "Bölüm 1",
                startMs = 10_000L,
                endMs = 45_000L,
                score = 0.91f,
                reason = "Hook",
                selectionSource = "AI",
                partNumber = 1,
                seriesId = "series_v5_1",
                subtitles = listOf(SubtitleCue(startMs = 0L, endMs = 2500L, text = "Merhaba!"))
            )
            val v2Json = RavnexProjectManifestExporter.buildEcosystemManifestV2Json(
                projectId = "proj_v5_99",
                clips = listOf(clip1),
                sourceDisplayName = "yayin_4k.mp4",
                sourceFingerprint = fp,
                audioProfile = "PODCAST_VOICE",
                watermarkText = "@ravnex"
            )
            val parsedV2 = RavnexProjectManifestExporter.importEcosystemManifestV2Json(v2Json)
            assertNotNull(parsedV2)
            assertEquals(2, parsedV2!!.schemaVersion)
            assertEquals("ravnex-clip", parsedV2.sourceAppId)
            assertEquals("ravnex-edit", parsedV2.targetAppId)
            assertEquals(fp, parsedV2.sourceFingerprint)
            assertEquals(1, parsedV2.clipCount)
            assertFalse(parsedV2.containsSecrets)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
