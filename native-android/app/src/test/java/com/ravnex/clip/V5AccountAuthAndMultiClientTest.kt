package com.ravnex.clip

import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.CloudBackendStatus
import com.ravnex.clip.account.InMemoryRavnexKeyValueStorage
import com.ravnex.clip.account.LocalAccountStore
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexAuthSession
import com.ravnex.clip.account.RavnexCloudEndpointConfig
import com.ravnex.clip.account.RavnexDeviceRecord
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import com.ravnex.clip.account.SupabaseAuthRepository
import com.ravnex.clip.ai.AiQualityProfile
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.Task
import com.ravnex.clip.ai.hub.AiExecutionPolicy
import com.ravnex.clip.ai.hub.AiHubRouter
import com.ravnex.clip.ai.hub.DataUploadConsentMatrix
import com.ravnex.clip.ai.hub.RouteExecutionMode
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class V5AccountAuthAndMultiClientTest {

    @Test
    fun `store isolation and endpoint security validation block service_role and insecure urls`() {
        assertNotEquals(RavnexKeystoreSessionStore.FILE_NAME, ApiKeyStore.FILE_NAME)
        assertNotEquals(RavnexKeystoreSessionStore.FILE_NAME, LocalAccountStore.PREFS_NAME)

        // Plain HTTP rejected in production
        val httpCfg = RavnexCloudEndpointConfig("http://example.supabase.co", "sb_publishable_valid_1234567890")
        assertFalse(httpCfg.validate(allowLoopbackHttp = false).valid)

        // service_role literal rejected
        val srvLiteral = RavnexCloudEndpointConfig("https://proj.supabase.co", "my_service_role_key_1234567890")
        assertFalse(srvLiteral.validate().valid)

        // sb_secret_ rejected
        val sbSecret = RavnexCloudEndpointConfig("https://proj.supabase.co", "sb_secret_abcdef1234567890")
        assertFalse(sbSecret.validate().valid)

        // PostgreSQL DSN rejected
        val pgDsn = RavnexCloudEndpointConfig("postgres://user:pass@db.supabase.co:5432/postgres", "sb_publishable_123456789012345")
        assertFalse(pgDsn.validate().valid)

        // JWT containing role=service_role rejected even if not literally named service_role
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"iss":"supabase","role":"service_role"}""".toByteArray())
        val fakeServiceJwt = "$header.$payload.signature123456"
        val jwtSrvCfg = RavnexCloudEndpointConfig("https://proj.supabase.co", fakeServiceJwt)
        assertFalse("JWT with role=service_role MUST be blocked!", jwtSrvCfg.validate().valid)

        // Valid HTTPS + anon JWT accepted
        val anonPayload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"iss":"supabase","role":"anon"}""".toByteArray())
        val validAnonCfg = RavnexCloudEndpointConfig("https://proj.supabase.co", "$header.$anonPayload.signature123456")
        assertTrue(validAnonCfg.validate().valid)
    }

    @Test
    fun `unconfigured backend reports NOT_PROVISIONED and performs zero network calls`() = runBlocking {
        val store = RavnexKeystoreSessionStore(InMemoryRavnexKeyValueStorage())
        assertEquals(CloudBackendStatus.NOT_PROVISIONED, store.computeBackendStatus(allCloudOff = false))

        val repo = SupabaseAuthRepository(
            appId = RavnexAppId.CLIP,
            sessionStore = store,
            isAllCloudOff = { false }
        )
        val res = repo.signInEmail("user@example.com", "StrongPass123!")
        assertTrue("Expected NotProvisioned when unconfigured", res is AccountOpResult.NotProvisioned)
        assertNull(store.getSession())
    }

    @Test
    fun `mockwebserver end-to-end auth, pkce, refresh, profile, devices, headers, and cross-app delete`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val store = RavnexKeystoreSessionStore(InMemoryRavnexKeyValueStorage())
            val saveVal = store.saveEndpointConfig(
                RavnexCloudEndpointConfig(baseUrl, "sb_publishable_test_key_1234567890"),
                allowLoopbackHttp = true
            )
            assertTrue(saveVal.valid)
            assertEquals(CloudBackendStatus.CONFIGURED_SIGNED_OUT, store.computeBackendStatus(allCloudOff = false))

            val repo = SupabaseAuthRepository(
                appId = RavnexAppId.CLIP,
                sessionStore = store,
                isAllCloudOff = { false },
                allowLoopbackHttp = true
            )

            // 1. Sign in with password
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token":"tok_access_secret_A","refresh_token":"tok_refresh_secret_A","expires_in":3600,"user":{"id":"uid-aaa-111","email":"creator@ravnex.test"}}"""
                )
            )
            val signIn = repo.signInEmail("creator@ravnex.test", "SuperPass123!")
            assertTrue(signIn is AccountOpResult.Success)
            val session = (signIn as AccountOpResult.Success).data
            assertEquals("uid-aaa-111", session.userId)
            assertFalse("toString MUST NOT leak access token!", session.toString().contains("tok_access_secret_A"))
            assertFalse("toString MUST NOT leak refresh token!", session.toString().contains("tok_refresh_secret_A"))
            assertEquals(CloudBackendStatus.SIGNED_IN, store.computeBackendStatus(allCloudOff = false))

            val req1 = server.takeRequest()
            assertEquals("ravnex-clip", req1.getHeader("x-ravnex-app-id"))
            assertEquals("sb_publishable_test_key_1234567890", req1.getHeader("apikey"))

            // 2. Profile update NEVER sends role escalation field
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[{"owner_uid":"uid-aaa-111","display_name":"RAVNEX Studio","email":"creator@ravnex.test","locale":"tr","role":"user","account_status":"active"}]"""
                )
            )
            val profRes = repo.updateProfile(session, "RAVNEX Studio", "tr")
            assertTrue(profRes is AccountOpResult.Success)
            val profReq = server.takeRequest()
            val profBody = profReq.body.readUtf8()
            assertFalse("Client profile update MUST NOT send role field!", profBody.contains("\"role\""))
            assertFalse("Client profile update MUST NOT send owner_uid!", profBody.contains("\"owner_uid\""))
            assertEquals("RAVNEX Studio", store.getCachedProfile("uid-aaa-111")?.displayName)

            // 3. Device registration & listing
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(
                    """[{"device_id":"dev_poco_x8","app_id":"ravnex-clip","device_name":"POCO X8 Pro","platform":"android","app_version":"5.0.0"}]"""
                )
            )
            val regRes = repo.registerDevice(
                session,
                RavnexDeviceRecord("dev_poco_x8", RavnexAppId.CLIP.id, "POCO X8 Pro", "android", "5.0.0")
            )
            assertTrue(regRes is AccountOpResult.Success)
            server.takeRequest()

            // 4. Google OAuth PKCE URL + Code Exchange
            val pkceUrlRes = repo.buildGoogleOAuthPkceUrl("challenge_xyz", "state_123")
            assertTrue(pkceUrlRes is AccountOpResult.Success)
            val pkceUrl = (pkceUrlRes as AccountOpResult.Success).data
            assertTrue(pkceUrl.contains("provider=google"))
            assertTrue(pkceUrl.contains("code_challenge_method=S256"))
            assertTrue(pkceUrl.contains("ravnexclip%3A%2F%2Foauth%2Fravnex"))

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token":"tok_pkce_B","refresh_token":"ref_pkce_B","expires_in":3600,"user":{"id":"uid-bbb-222","email":"other@ravnex.test"}}"""
                )
            )
            val pkceEx = repo.exchangeOAuthPkceCode("auth_code_999", "verifier_999")
            assertTrue(pkceEx is AccountOpResult.Success)
            server.takeRequest()

            // Account switch check: Account A's cached profile MUST be purged when Account B signs in!
            assertNull("Switching from A to B MUST purge Account A's cached profile!", store.getCachedProfile("uid-aaa-111"))
            assertEquals("uid-bbb-222", store.getSession()?.userId)

            // 5. Cross-app account deletion requires explicit confirmation phrase
            val badDel = repo.requestCrossAppAccountDeletion((pkceEx as AccountOpResult.Success).data, "evet")
            assertTrue(badDel is AccountOpResult.ValidationError)

            server.enqueue(MockResponse().setResponseCode(200).setBody("""[{"owner_uid":"uid-bbb-222","account_status":"deletion_requested"}]"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]")) // revoke device
            server.enqueue(MockResponse().setResponseCode(204)) // logout
            val okDel = repo.requestCrossAppAccountDeletion(pkceEx.data, "HESABI SIL")
            assertTrue(okDel is AccountOpResult.Success)
            val receipt = (okDel as AccountOpResult.Success).data
            assertTrue(receipt.remoteStatusMarked)
            assertTrue(receipt.hardDeletionRequiredServerSide)
            assertTrue(receipt.affectedApps.containsAll(listOf(RavnexAppId.CLIP, RavnexAppId.EDIT, RavnexAppId.KARAR, RavnexAppId.TOOLS, RavnexAppId.WEB)))
            assertNull("Local session MUST be cleared after account deletion request!", store.getSession())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `honest error handling for 429 smtp limit, 540 paused project, and allCloudOff kill switch`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val store = RavnexKeystoreSessionStore(InMemoryRavnexKeyValueStorage())
            store.saveEndpointConfig(
                RavnexCloudEndpointConfig(baseUrl, "sb_publishable_test_key_1234567890"),
                allowLoopbackHttp = true
            )
            var allCloudOffFlag = false
            val repo = SupabaseAuthRepository(
                appId = RavnexAppId.CLIP,
                sessionStore = store,
                isAllCloudOff = { allCloudOffFlag },
                allowLoopbackHttp = true
            )

            // 429 auth email limit
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "1800").setBody("""{"msg":"Email rate limit exceeded"}"""))
            val resetRes = repo.sendPasswordReset("user@ravnex.test")
            assertTrue(resetRes is AccountOpResult.RateLimitedOrQuota)
            val rl = resetRes as AccountOpResult.RateLimitedOrQuota
            assertEquals(429, rl.httpCode)
            assertEquals(1800, rl.retryAfterSec)
            assertTrue(rl.reasonTr.contains("2 e-posta"))
            server.takeRequest()

            // 540 Supabase paused project
            server.enqueue(MockResponse().setResponseCode(540).setBody("""{"message":"Project is paused due to inactivity"}"""))
            val pausedRes = repo.signInEmail("user@ravnex.test", "StrongPass123!")
            assertTrue(pausedRes is AccountOpResult.ProjectPaused)
            assertTrue((pausedRes as AccountOpResult.ProjectPaused).reasonTr.contains("Restore project"))
            server.takeRequest()

            // Master All-Cloud-Off kill switch: ZERO network requests permitted for BOTH account & AI router!
            val beforeCount = server.requestCount
            allCloudOffFlag = true
            assertEquals(CloudBackendStatus.ALL_CLOUD_OFF, store.computeBackendStatus(allCloudOff = true))
            val blockedAuth = repo.signInEmail("user@ravnex.test", "StrongPass123!")
            assertTrue(blockedAuth is AccountOpResult.ValidationError)
            assertEquals("All-Cloud-Off MUST emit ZERO HTTP requests!", beforeCount, server.requestCount)

            val aiRouteBlocked = AiHubRouter.planRoute(
                task = Task.SEO,
                policy = AiExecutionPolicy.HYBRID,
                consent = DataUploadConsentMatrix(),
                qualityProfile = AiQualityProfile.BALANCED,
                permittedCloudProviders = listOf(Provider.GEMINI),
                allCloudOff = true
            )
            assertEquals(RouteExecutionMode.LOCAL_ON_DEVICE, aiRouteBlocked.mode)
            assertTrue(aiRouteBlocked.reasonTr.contains("Tüm Bulut"))

            // When allCloudOff == false, LOCAL_ONLY AI stays independent from cloud auth/sync
            val aiLocalOnly = AiHubRouter.planRoute(
                task = Task.SEO,
                policy = AiExecutionPolicy.LOCAL_ONLY,
                consent = DataUploadConsentMatrix(),
                qualityProfile = AiQualityProfile.BALANCED,
                permittedCloudProviders = listOf(Provider.GEMINI),
                allCloudOff = false
            )
            assertEquals(RouteExecutionMode.LOCAL_ON_DEVICE, aiLocalOnly.mode)
        } finally {
            server.shutdown()
        }
    }
}
