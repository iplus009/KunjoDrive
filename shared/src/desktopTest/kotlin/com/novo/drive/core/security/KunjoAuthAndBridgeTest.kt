package com.novo.drive.core.security

import com.novo.drive.core.bridge.KunjoBridgeImpl
import com.novo.drive.core.bridge.SecurityBridge
import com.novo.drive.core.common.AppResult
import com.novo.drive.core.common.bi
import com.novo.drive.core.family.FamilyAccessManager
import com.novo.drive.core.family.FamilyPolicyGuard
import com.novo.drive.core.network.GeoLocation
import com.novo.drive.core.network.KunjoUserDto
import com.novo.drive.core.network.PatchOutcome
import com.novo.drive.core.network.SupabaseLookupResult
import com.novo.drive.core.network.SupabaseRegisterOutcome
import com.novo.drive.core.network.SupabaseRestClient
import com.novo.drive.core.telegram.TelegramCredentials
import com.novo.drive.data.repository.KunjoAuthRepository
import com.novo.drive.data.repository.KunjoAuthResult
import com.novo.drive.data.repository.KunjoRestoreResult
import com.novo.drive.data.repository.SyncHarness
import com.novo.drive.domain.model.AccountRole
import com.novo.drive.domain.model.AppLanguage
import com.novo.drive.domain.model.DriveChannel
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.ChannelRepository
import com.novo.drive.domain.repository.SettingsRepository
import com.novo.drive.domain.repository.TelegramAuthRepository
import com.novo.drive.testing.unused
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

class KunjoAuthAndBridgeTest {

    private val bengaliRegex = Regex("[\\u0980-\\u09FF]")

    private fun fakeSettings(): Pair<SettingsRepository, MutableStateFlow<UserPreferences>> {
        val state = MutableStateFlow(UserPreferences())
        val repo = object : SettingsRepository by unused() {
            override val preferences: Flow<UserPreferences> = state
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                state.value = transform(state.value)
            }
        }
        return repo to state
    }

    @Test
    fun `default KunjoBridgeImpl security bridge fails closed on vault key check`() {
        val bridge = KunjoBridgeImpl()
        assertFalse(bridge.security.verifyVaultKey("1234"))
        assertFalse(bridge.security.verifyVaultKey("any-pin"))
    }

    @Test
    fun `KunjoBridgeImpl delegates to injected SecurityBridge`() {
        val customSecurity = object : SecurityBridge {
            override val isVaultLocked: StateFlow<Boolean> = MutableStateFlow(true)
            override val isGhostVaultActive: StateFlow<Boolean> = MutableStateFlow(false)
            override fun verifyVaultKey(key: String): Boolean = key == "998877"
            override fun isAppTampered(): Boolean = false
        }
        val bridge = KunjoBridgeImpl(customSecurityBridge = customSecurity)
        assertTrue(bridge.security.verifyVaultKey("998877"))
        assertFalse(bridge.security.verifyVaultKey("000000"))
    }

    @Test
    fun `resetPasswordVerified rejects null or mismatched Telegram user ID`() = runBlocking {
        val (settings, _) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val validSalt = Base64.getEncoder().encodeToString("1234567890abcdef".toByteArray())
        val storedDto = KunjoUserDto(
            username = "alice",
            auth_hash = "old-hash",
            encrypted_session_blob = "old-blob",
            encryption_salt = validSalt,
            iv_vector = "iv",
            account_type = "MAIN",
            telegram_user_id = 777888999L
        )
        var updatedCalled = false

        val noId = repo.resetPasswordVerified(
            username = "alice",
            newPassword = "newPassword123",
            freshSessionString = "session-v2",
            verifiedTelegramUserId = null,
            fetchUser = { storedDto },
            updateCredentials = { _, _, _, _, _, _ -> updatedCalled = true; true }
        )
        assertTrue(noId is KunjoAuthResult.Error)
        assertFalse(updatedCalled)

        val wrongId = repo.resetPasswordVerified(
            username = "alice",
            newPassword = "newPassword123",
            freshSessionString = "session-v2",
            verifiedTelegramUserId = 111222333L,
            fetchUser = { storedDto },
            updateCredentials = { _, _, _, _, _, _ -> updatedCalled = true; true }
        )
        assertTrue(wrongId is KunjoAuthResult.Error)
        assertFalse(updatedCalled)
    }

    @Test
    fun `resetPasswordVerified succeeds for verified owner and preserves SUB role`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val validSalt = Base64.getEncoder().encodeToString("1234567890abcdef".toByteArray())
        val storedDto = KunjoUserDto(
            username = "bob_sub",
            auth_hash = "old-hash",
            encrypted_session_blob = "old-blob",
            encryption_salt = validSalt,
            iv_vector = "iv",
            account_type = "SUB",
            telegram_user_id = 555666777L
        )
        var updatedUser = ""

        val ok = repo.resetPasswordVerified(
            username = "bob_sub",
            newPassword = "strongPassword1!",
            freshSessionString = "session-bob",
            verifiedTelegramUserId = 555666777L,
            fetchUser = { storedDto },
            updateCredentials = { u, _, _, _, _, _ -> updatedUser = u; true }
        )
        assertTrue(ok is KunjoAuthResult.Success)
        val success = ok as KunjoAuthResult.Success
        assertEquals("bob_sub", updatedUser)
        assertEquals("SUB", success.accountType)
        assertEquals("bob_sub", prefsState.value.kunjoUsername)
        assertEquals("SUB", prefsState.value.kunjoAccountType)
    }

    @Test
    fun `SupabaseRestClient encodes decodes and parses Telegram link marker in ip_address`() {
        val marker = com.novo.drive.core.network.SupabaseRestClient.encodeTelegramLinkMarker(777888999L, "@Alice_Tg")
        assertEquals("tg:777888999:Alice_Tg", marker)

        val (decodedId, decodedUser) = com.novo.drive.core.network.SupabaseRestClient.decodeTelegramLinkMarker(marker)
        assertEquals(777888999L, decodedId)
        assertEquals("Alice_Tg", decodedUser)

        val (nonMarkerId, nonMarkerUser) = com.novo.drive.core.network.SupabaseRestClient.decodeTelegramLinkMarker("192.168.1.10")
        assertEquals(0L, nonMarkerId)
        assertEquals(null, nonMarkerUser)
    }

    @Test
    fun `default language is English and bi helper respects explicit language`() {
        assertEquals(AppLanguage.ENGLISH, UserPreferences().language)
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode("invalid-code"))
        assertEquals(AppLanguage.BENGALI, AppLanguage.fromCode("bn"))

        assertEquals("English", bi("English", "বাংলা", AppLanguage.ENGLISH))
        assertEquals("বাংলা", bi("English", "বাংলা", AppLanguage.BENGALI))
    }

    @Test
    fun `SupabaseRestClient parseRegisterResponse classifies status codes and bounds error body`() {
        assertEquals(SupabaseRegisterOutcome.Success, SupabaseRestClient.parseRegisterResponse(201, ""))
        assertEquals(SupabaseRegisterOutcome.Success, SupabaseRestClient.parseRegisterResponse(204, ""))
        assertEquals(SupabaseRegisterOutcome.Conflict, SupabaseRestClient.parseRegisterResponse(409, "duplicate key"))

        val longError = "E".repeat(250)
        val failure = SupabaseRestClient.parseRegisterResponse(401, longError)
        assertTrue(failure is SupabaseRegisterOutcome.HttpFailure)
        failure as SupabaseRegisterOutcome.HttpFailure
        assertEquals(401, failure.code)
        assertEquals(160, failure.detail.length)
    }

    @Test
    fun `KunjoAuthRepository returns English validation and Supabase errors by default and Bengali when selected`() = runBlocking {
        val (settings, _) = fakeSettings()
        val repo = KunjoAuthRepository(settings)

        val shortUser = repo.registerUsernameOnly("ab")
        assertTrue(shortUser is KunjoAuthResult.Error)
        val shortMsg = (shortUser as KunjoAuthResult.Error).message
        assertFalse("Expected English error but got: $shortMsg", bengaliRegex.containsMatchIn(shortMsg))
        assertTrue(shortMsg.contains("at least 3", ignoreCase = true))

        val badChars = repo.registerUsernameOnly("Bad-Name!")
        assertTrue(badChars is KunjoAuthResult.Error)
        val badCharsMsg = (badChars as KunjoAuthResult.Error).message
        assertFalse("Expected English error but got: $badCharsMsg", bengaliRegex.containsMatchIn(badCharsMsg))
        assertTrue(badCharsMsg.contains("lowercase", ignoreCase = true))

        val shortPass = repo.registerAccount("alice_test", "123")
        assertTrue(shortPass is KunjoAuthResult.Error)
        val shortPassMsg = (shortPass as KunjoAuthResult.Error).message
        assertFalse("Expected English error but got: $shortPassMsg", bengaliRegex.containsMatchIn(shortPassMsg))
        assertTrue(shortPassMsg.contains("6 characters", ignoreCase = true))

        listOf(
            SupabaseRegisterOutcome.MissingConfiguration,
            SupabaseRegisterOutcome.Conflict,
            SupabaseRegisterOutcome.HttpFailure(403, "RLS denied"),
            SupabaseRegisterOutcome.NetworkFailure("timeout")
        ).forEach { outcome ->
            val enMsg = repo.formatRegisterFailure(outcome, "alice_test", AppLanguage.ENGLISH)
            assertFalse("Expected pure English for $outcome: $enMsg", bengaliRegex.containsMatchIn(enMsg))
            val bnMsg = repo.formatRegisterFailure(outcome, "alice_test", AppLanguage.BENGALI)
            assertTrue("Expected Bengali for $outcome: $bnMsg", bengaliRegex.containsMatchIn(bnMsg))
        }

        settings.update { it.copy(language = AppLanguage.BENGALI) }
        val bnValidation = repo.registerUsernameOnly("ab")
        assertTrue(bnValidation is KunjoAuthResult.Error)
        assertTrue(bengaliRegex.containsMatchIn((bnValidation as KunjoAuthResult.Error).message))
    }

    @Test
    fun `restoreExistingAccountWith restores account by telegramUserId and updates local preferences`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val storedDto = KunjoUserDto(
            username = "ismail",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -1003982668563L,
            account_type = "MAIN",
            telegram_user_id = 987654321L
        )
        var channelLookupCalled = false
        var linkCalled = false

        val result = repo.restoreExistingAccountWith(
            telegramUserId = 987654321L,
            storageChannelId = null,
            telegramUsername = null,
            fetchByTelegramUserId = { id -> if (id == 987654321L) storedDto else null },
            fetchByPrimaryChannelId = { channelLookupCalled = true; null },
            linkTelegram = { _, _, _ -> linkCalled = true; true }
        )

        assertTrue(result is KunjoAuthResult.Success)
        val success = result as KunjoAuthResult.Success
        assertEquals("ismail", success.username)
        assertEquals("MAIN", success.accountType)
        assertFalse(channelLookupCalled)
        assertFalse(linkCalled)
        assertEquals("ismail", prefsState.value.kunjoUsername)
        assertEquals("MAIN", prefsState.value.kunjoAccountType)
        assertTrue(prefsState.value.kunjoCanUpload)
        assertEquals(-1003982668563L, prefsState.value.storageChatId)
    }

    @Test
    fun `restoreExistingAccountWith restores legacy unlinked account by negative primaryChannelId and backfills telegram_user_id`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val legacyDto = KunjoUserDto(
            username = "ismail",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -1003982668563L,
            account_type = "MAIN",
            telegram_user_id = null
        )
        var linkedArgs: Triple<String, Long, String?>? = null

        val result = repo.restoreExistingAccountWith(
            telegramUserId = 123456789L,
            storageChannelId = -1003982668563L,
            telegramUsername = "ismail_tg",
            fetchByTelegramUserId = { null },
            fetchByPrimaryChannelId = { ch -> if (ch == -1003982668563L) legacyDto else null },
            linkTelegram = { u, tgId, tgUser -> linkedArgs = Triple(u, tgId, tgUser); true }
        )

        assertTrue(result is KunjoAuthResult.Success)
        assertEquals("ismail", (result as KunjoAuthResult.Success).username)
        assertEquals(Triple("ismail", 123456789L, "ismail_tg"), linkedArgs)
        assertEquals("ismail", prefsState.value.kunjoUsername)
        assertEquals(-1003982668563L, prefsState.value.storageChatId)
    }

    @Test
    fun `restoreExistingAccountWith does not restore channel-matched row owned by a different telegramUserId`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val otherOwnerRow = KunjoUserDto(
            username = "other_owner",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -1003982668563L,
            account_type = "MAIN",
            telegram_user_id = 999111222L
        )
        var linkCalled = false

        val result = repo.restoreExistingAccountWith(
            telegramUserId = 123456789L,
            storageChannelId = -1003982668563L,
            telegramUsername = "attacker",
            fetchByTelegramUserId = { null },
            fetchByPrimaryChannelId = { otherOwnerRow },
            linkTelegram = { _, _, _ -> linkCalled = true; true }
        )

        assertNull(result)
        assertFalse(linkCalled)
        assertEquals("", prefsState.value.kunjoUsername)
    }

    @Test
    fun `registerUsernameOnlyWith reclaims own account by telegramUserId or legacy channel match and rejects another users username`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        var registerCalled = false
        var linkedArgs: Triple<String, Long, String?>? = null

        val ownedByTg = KunjoUserDto(
            username = "ismail_tg_owner",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -100555L,
            account_type = "MAIN",
            telegram_user_id = 444555666L
        )
        val tgReclaim = repo.registerUsernameOnlyWith(
            username = "ismail_tg_owner",
            storageChannelId = -100555L,
            telegramUserId = 444555666L,
            telegramUsername = null,
            fetchByUsername = { ownedByTg },
            registerUser = { registerCalled = true; SupabaseRegisterOutcome.Success },
            linkTelegram = { u, id, un -> linkedArgs = Triple(u, id, un); true },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(tgReclaim is KunjoAuthResult.Success)
        assertFalse(registerCalled)
        assertEquals("ismail_tg_owner", prefsState.value.kunjoUsername)

        // Reset local prefs to simulate fresh install reclaiming legacy unlinked row via channel match
        settings.update { it.copy(kunjoUsername = "", storageChatId = null) }
        linkedArgs = null
        val legacyRow = KunjoUserDto(
            username = "ismail",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -1003982668563L,
            account_type = "MAIN",
            telegram_user_id = null
        )
        val channelReclaim = repo.registerUsernameOnlyWith(
            username = "ismail",
            storageChannelId = -1003982668563L,
            telegramUserId = 777111222L,
            telegramUsername = "ismail_new",
            fetchByUsername = { legacyRow },
            registerUser = { registerCalled = true; SupabaseRegisterOutcome.Success },
            linkTelegram = { u, id, un -> linkedArgs = Triple(u, id, un); true },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(channelReclaim is KunjoAuthResult.Success)
        assertFalse(registerCalled)
        assertEquals(Triple("ismail", 777111222L, "ismail_new"), linkedArgs)
        assertEquals("ismail", prefsState.value.kunjoUsername)

        // Reject another user's username when neither telegramUserId nor primaryChannelId matches
        settings.update { it.copy(kunjoUsername = "") }
        val strangerRow = KunjoUserDto(
            username = "someone_else",
            auth_hash = "",
            encrypted_session_blob = "",
            encryption_salt = "",
            iv_vector = "",
            primary_channel_id = -100999888777L,
            account_type = "MAIN",
            telegram_user_id = 888999000L
        )
        val rejected = repo.registerUsernameOnlyWith(
            username = "someone_else",
            storageChannelId = -1003982668563L,
            telegramUserId = 777111222L,
            telegramUsername = "ismail_new",
            fetchByUsername = { strangerRow },
            registerUser = { registerCalled = true; SupabaseRegisterOutcome.Success },
            linkTelegram = { _, _, _ -> true },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(rejected is KunjoAuthResult.Error)
        assertTrue((rejected as KunjoAuthResult.Error).message.contains("already taken", ignoreCase = true))
    }

    @Test
    fun `restoreExistingAccountDetailedWith returns Error on network failure instead of NotFound`() = runBlocking {
        val (settings, _) = fakeSettings()
        val repo = KunjoAuthRepository(settings)

        val result = repo.restoreExistingAccountDetailedWith(
            telegramUserId = 123456L,
            storageChannelId = -100123L,
            telegramUsername = "ismail",
            fetchByTelegramUserId = { SupabaseLookupResult.Error("HTTP 503") },
            fetchByPrimaryChannelId = { SupabaseLookupResult.NotFound },
            linkTelegram = { _, _, _ -> true }
        )
        assertTrue(result is KunjoRestoreResult.Error)
        assertTrue((result as KunjoRestoreResult.Error).message.contains("HTTP 503"))
    }

    @Test
    fun `registerUsernameOnlyWith rejects passwordless reclaim of unlinked password-protected account`() = runBlocking {
        val (settings, _) = fakeSettings()
        val repo = KunjoAuthRepository(settings)
        val protectedDto = KunjoUserDto(
            username = "protected_user",
            auth_hash = "non-blank-bcrypt-or-sha-hash",
            encrypted_session_blob = "blob",
            encryption_salt = "salt",
            iv_vector = "iv",
            primary_channel_id = -100555L,
            account_type = "MAIN",
            telegram_user_id = null
        )
        var registerCalled = false
        val rejected = repo.registerUsernameOnlyWith(
            username = "protected_user",
            storageChannelId = -100555L,
            telegramUserId = 424242L,
            telegramUsername = "protected_user",
            fetchByUsername = { protectedDto },
            registerUser = { registerCalled = true; SupabaseRegisterOutcome.Success },
            linkTelegram = { _, _, _ -> true },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(rejected is KunjoAuthResult.Error)
        assertFalse(registerCalled)
    }

    @Test
    fun `SupabaseRestClient encodeSessionCredentialPatch omits null or blank encryption_salt`() {
        val withoutSalt = SupabaseRestClient.encodeSessionCredentialPatch(
            authHash = "hash1",
            encryptedBlob = "blob1",
            ivVector = "iv1",
            primaryChannelId = null,
            encryptionSalt = null
        )
        assertFalse("Must not send encryption_salt:null: $withoutSalt", withoutSalt.contains("encryption_salt"))

        val withChannelNoSalt = SupabaseRestClient.encodeSessionCredentialPatch(
            authHash = "hash1",
            encryptedBlob = "blob1",
            ivVector = "iv1",
            primaryChannelId = -100123L,
            encryptionSalt = ""
        )
        assertFalse("Must not send blank encryption_salt: $withChannelNoSalt", withChannelNoSalt.contains("encryption_salt"))
        assertTrue(withChannelNoSalt.contains("-100123"))

        val withSalt = SupabaseRestClient.encodeSessionCredentialPatch(
            authHash = "hash1",
            encryptedBlob = "blob1",
            ivVector = "iv1",
            primaryChannelId = null,
            encryptionSalt = "c2FsdA=="
        )
        assertTrue(withSalt.contains("\"encryption_salt\":\"c2FsdA==\""))
    }

    @Test
    fun `SupabaseRestClient combineTelegramLookupResults propagates transient errors instead of NotFound`() {
        val transientErr = SupabaseLookupResult.Error("HTTP 503 Service Unavailable")
        val combined1 = SupabaseRestClient.combineTelegramLookupResults(transientErr, SupabaseLookupResult.NotFound)
        assertTrue(combined1 is SupabaseLookupResult.Error)

        val combined2 = SupabaseRestClient.combineTelegramLookupResults(SupabaseLookupResult.NotFound, transientErr)
        assertTrue(combined2 is SupabaseLookupResult.Error)

        val missingColErr = SupabaseLookupResult.Error("HTTP 400 column kunjo_users.telegram_user_id does not exist")
        val combined3 = SupabaseRestClient.combineTelegramLookupResults(missingColErr, SupabaseLookupResult.NotFound)
        assertEquals(SupabaseLookupResult.NotFound, combined3)

        val missingLinkedAtErr = SupabaseLookupResult.Error("HTTP 400 column kunjo_users.telegram_linked_at does not exist")
        val combined3b = SupabaseRestClient.combineTelegramLookupResults(missingLinkedAtErr, SupabaseLookupResult.NotFound)
        assertEquals(SupabaseLookupResult.NotFound, combined3b)

        val combined4 = SupabaseRestClient.combineTelegramLookupResults(
            SupabaseLookupResult.NotFound,
            SupabaseLookupResult.NotFound
        )
        assertEquals(SupabaseLookupResult.NotFound, combined4)
    }

    @Test
    fun `SupabaseRestClient fetchWithLegacySelectFallback retries legacy columns only on missing telegram column HTTP 400`() {
        val sampleDto = KunjoUserDto(
            username = "legacy_user",
            auth_hash = "hash",
            encrypted_session_blob = "blob",
            encryption_salt = "salt",
            iv_vector = "iv"
        )

        listOf("telegram_user_id", "telegram_linked_at").forEach { missingCol ->
            val seenSelects = mutableListOf<String>()
            val result = SupabaseRestClient.fetchWithLegacySelectFallback { cols ->
                seenSelects += cols
                if (cols == SupabaseRestClient.AUTH_USER_SELECT_COLUMNS) {
                    SupabaseLookupResult.Error("HTTP 400 {\"message\":\"column kunjo_users.$missingCol does not exist\"}")
                } else {
                    SupabaseLookupResult.Found(sampleDto)
                }
            }
            assertEquals(
                listOf(
                    SupabaseRestClient.AUTH_USER_SELECT_COLUMNS,
                    SupabaseRestClient.LEGACY_AUTH_USER_SELECT_COLUMNS
                ),
                seenSelects
            )
            assertEquals(SupabaseLookupResult.Found(sampleDto), result)
        }

        listOf(
            SupabaseLookupResult.Error("HTTP 500 Internal Server Error"),
            SupabaseLookupResult.Error("HTTP 400 invalid input syntax for type bigint"),
            SupabaseLookupResult.NotFound
        ).forEach { nonRetryResult ->
            var calls = 0
            val result = SupabaseRestClient.fetchWithLegacySelectFallback {
                calls++
                nonRetryResult
            }
            assertEquals(1, calls)
            assertEquals(nonRetryResult, result)
        }
    }

    @Test
    fun `T1_2 linkTelegramUserIdWith only falls back to ip_address on MissingColumn`() {
        assertEquals(PatchOutcome.Updated, SupabaseRestClient.classifyPatchResponse(200, "[{\"id\":1}]"))
        assertEquals(PatchOutcome.RejectedOrNotFound, SupabaseRestClient.classifyPatchResponse(200, "[]"))
        assertEquals(
            PatchOutcome.MissingColumn,
            SupabaseRestClient.classifyPatchResponse(400, "{\"message\":\"column kunjo_users.telegram_user_id does not exist\"}")
        )
        assertEquals(PatchOutcome.Failed, SupabaseRestClient.classifyPatchResponse(500, "internal error"))

        // RejectedOrNotFound (row already owned by another Telegram user) MUST NOT fall back to ip_address.
        val rejectedEndpoints = mutableListOf<String>()
        assertFalse(
            SupabaseRestClient.linkTelegramUserIdWith("alice", 123456L, "alice_tg") { endpoint, _ ->
                rejectedEndpoints += endpoint
                PatchOutcome.RejectedOrNotFound
            }
        )
        assertEquals(1, rejectedEndpoints.size)
        assertTrue(rejectedEndpoints.single().contains("telegram_user_id"))

        // Transient failure MUST NOT fall back to ip_address.
        val failedEndpoints = mutableListOf<String>()
        assertFalse(
            SupabaseRestClient.linkTelegramUserIdWith("alice", 123456L, "alice_tg") { endpoint, _ ->
                failedEndpoints += endpoint
                PatchOutcome.Failed
            }
        )
        assertEquals(1, failedEndpoints.size)

        // MissingColumn DOES fall back to ip_address marker.
        val fallbackEndpoints = mutableListOf<String>()
        assertTrue(
            SupabaseRestClient.linkTelegramUserIdWith("alice", 123456L, "alice_tg") { endpoint, _ ->
                fallbackEndpoints += endpoint
                if (fallbackEndpoints.size == 1) PatchOutcome.MissingColumn else PatchOutcome.Updated
            }
        )
        assertEquals(2, fallbackEndpoints.size)
        assertTrue(fallbackEndpoints[1].contains("ip_address"))
    }

    @Test
    fun `T1_2 updateSessionCredentialsWith fails closed without proof and enforces verifiedTelegramUserId`() {
        var patchCalls = 0
        val unauthenticated = SupabaseRestClient.updateSessionCredentialsWith(
            username = "alice",
            authHash = "new-hash",
            encryptedBlob = "blob",
            ivVector = "iv",
            primaryChannelId = null,
            expectedCurrentAuthHash = null,
            verifiedTelegramUserId = null
        ) { _, _ ->
            patchCalls++
            PatchOutcome.Updated
        }
        assertFalse(unauthenticated)
        assertEquals(0, patchCalls)

        val zeroTg = SupabaseRestClient.updateSessionCredentialsWith(
            username = "alice",
            authHash = "new-hash",
            encryptedBlob = "blob",
            ivVector = "iv",
            primaryChannelId = null,
            expectedCurrentAuthHash = "  ",
            verifiedTelegramUserId = 0L
        ) { _, _ ->
            patchCalls++
            PatchOutcome.Updated
        }
        assertFalse(zeroTg)
        assertEquals(0, patchCalls)

        val endpoints = mutableListOf<String>()
        val ok = SupabaseRestClient.updateSessionCredentialsWith(
            username = "alice",
            authHash = "new-hash",
            encryptedBlob = "blob",
            ivVector = "iv",
            primaryChannelId = null,
            verifiedTelegramUserId = 777888999L
        ) { endpoint, _ ->
            endpoints += endpoint
            PatchOutcome.Updated
        }
        assertTrue(ok)
        assertEquals(1, endpoints.size)
        assertTrue(endpoints.single().contains("telegram_user_id=eq.777888999"))
    }

    @Test
    fun `T1_10 registerAccountWith sets 500MB default stream limit for SUB accounts`() = runBlocking {
        val (settings, prefsState) = fakeSettings()
        val repo = KunjoAuthRepository(settings)

        val subResult = repo.registerAccountWith(
            username = "sub_new_user",
            password = "strongPassword123",
            accountType = "sub",
            storageChannelId = -100123456L,
            fetchByUsername = { null },
            registerUser = { SupabaseRegisterOutcome.Success },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(subResult is KunjoAuthResult.Success)
        assertEquals("SUB", prefsState.value.kunjoAccountType)
        assertEquals(500, prefsState.value.kunjoMaxStreamSizeMb)
        assertFalse(prefsState.value.kunjoCanUpload)

        val mainResult = repo.registerAccountWith(
            username = "main_new_user",
            password = "strongPassword123",
            accountType = "main",
            storageChannelId = -100654321L,
            fetchByUsername = { null },
            registerUser = { SupabaseRegisterOutcome.Success },
            fetchLocation = { GeoLocation() }
        )
        assertTrue(mainResult is KunjoAuthResult.Success)
        assertEquals("MAIN", prefsState.value.kunjoAccountType)
        assertEquals(0, prefsState.value.kunjoMaxStreamSizeMb)
        assertTrue(prefsState.value.kunjoCanUpload)
    }

    @Test
    fun `T1_3 FamilyAccessManager formats ASCII PINs under Arabic locale and rejects non-ASCII digits`() = runBlocking {
        val prevLocale = Locale.getDefault()
        val harness = SyncHarness()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val state = MutableStateFlow(UserPreferences(accountRole = AccountRole.OWNER, storageChatId = -100777L))
            val settings = object : SettingsRepository by unused() {
                override val preferences: Flow<UserPreferences> = state
                override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                    state.value = transform(state.value)
                }
                override suspend fun getTelegramCredentials(): TelegramCredentials =
                    TelegramCredentials(12345, "0123456789abcdef0123456789abcdef")
            }
            val channels = object : ChannelRepository by unused() {
                override suspend fun create(label: String): AppResult<DriveChannel> = AppResult.Success(
                    DriveChannel(
                        chatId = -100888L,
                        title = label,
                        fileCount = 0,
                        remoteFileCount = 0,
                        storedBytes = 0L,
                        backupFolders = emptySet(),
                        photoPath = null,
                        isActive = false,
                        isIndexed = false,
                        lastOpenedAt = 0L
                    )
                )
            }
            val tgAuth = object : TelegramAuthRepository by unused() {
                override suspend fun configure(credentials: TelegramCredentials): AppResult<Unit> = AppResult.Success(Unit)
            }
            val manager = FamilyAccessManager(harness.database.familyDao(), settings, channels, tgAuth)

            val created = manager.createSlotInvite(1, "Sister", 10, 7)
            assertTrue(created is AppResult.Success)
            val invite = (created as AppResult.Success).value
            assertEquals(6, invite.pairingPin.length)
            assertTrue("Expected ASCII digits but got: ${invite.pairingPin}", invite.pairingPin.all { it in '0'..'9' })

            // Arabic-Indic digits must be rejected even though Char.isDigit() is true for them.
            val arabicDigitsPin = "\u0661\u0662\u0663\u0664\u0665\u0666"
            assertTrue(arabicDigitsPin.all(Char::isDigit))
            val rejected = manager.acceptFamilyInvite(invite.inviteToken, arabicDigitsPin)
            assertTrue(rejected is AppResult.Failure)

            val accepted = manager.acceptFamilyInvite(invite.inviteToken, invite.pairingPin)
            assertTrue(accepted is AppResult.Success)
            assertEquals(6, (accepted as AppResult.Success).value.version)
        } finally {
            Locale.setDefault(prevLocale)
            harness.close()
        }
    }

    @Test
    fun `T1_9 NativeSecurityBridge signs v6 per-Owner Ed25519 grants, interoperates with JDK Ed25519, and keeps v5 read-only grace`() {
        val originalDelegate = NativeSecurityBridge.defaultFallback
        try {
            NativeSecurityBridge.resetOwnerEd25519KeyPairForTest()
            val payload = FamilyPolicyGuard.canonicalGrantPayload(
                slotIndex = 1,
                memberName = "MemberOne",
                channelChatId = -100123456789L,
                quotaBytes = 10L * 1024L * 1024L * 1024L,
                maxFileBytes = FamilyPolicyGuard.MAX_FILE_BYTES,
                expiresAtMs = 0L,
                subKeyBase64 = "subKeyBase64Value"
            )

            val v6Sig = NativeSecurityBridge.signFamilyGrant(payload)
            assertTrue("Expected v6 signature prefix, got: $v6Sig", NativeSecurityBridge.isV6GrantSignature(v6Sig))
            assertTrue(NativeSecurityBridge.verifyFamilyGrant(payload, v6Sig))
            assertFalse(NativeSecurityBridge.verifyFamilyGrant("$payload-tampered", v6Sig))
            assertFalse(NativeSecurityBridge.verifyFamilyGrant(payload, "v6:bad:sig"))

            // Two distinct owners produce distinct keys and signatures.
            val ownerSeedA = ByteArray(32) { (it + 1).toByte() }
            val ownerSeedB = ByteArray(32) { (it + 41).toByte() }
            val sigA = NativeSecurityBridge.signFamilyGrantV6WithSeed(payload, ownerSeedA)
            val sigB = NativeSecurityBridge.signFamilyGrantV6WithSeed(payload, ownerSeedB)
            assertNotEquals(sigA, sigB)
            assertTrue(NativeSecurityBridge.verifyFamilyGrant(payload, sigA))
            assertTrue(NativeSecurityBridge.verifyFamilyGrant(payload, sigB))

            // Cross-verify our pure-Kotlin Ed25519 against JDK 17 JCA Ed25519 in both directions.
            val parts = sigA.removePrefix(NativeSecurityBridge.V6_GRANT_PREFIX).split(':')
            val pubBytes = Base64.getUrlDecoder().decode(parts[0])
            val sigBytes = Base64.getUrlDecoder().decode(parts[1])
            // X.509 SubjectPublicKeyInfo header for Ed25519 (OID 1.3.101.112)
            val x509Prefix = byteArrayOf(
                0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00
            )
            val jcaPub = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(x509Prefix + pubBytes))
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(jcaPub)
            verifier.update(payload.encodeToByteArray())
            assertTrue("Pure-Kotlin Ed25519 signature must verify under JDK 17 Ed25519", verifier.verify(sigBytes))

            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val signer = Signature.getInstance("Ed25519")
            signer.initSign(kp.private)
            signer.update(payload.encodeToByteArray())
            val jcaSig = signer.sign()
            val jcaRawPub = kp.public.encoded.copyOfRange(x509Prefix.size, kp.public.encoded.size)
            val enc = Base64.getUrlEncoder().withoutPadding()
            val jcaV6 = "${NativeSecurityBridge.V6_GRANT_PREFIX}${enc.encodeToString(jcaRawPub)}:${enc.encodeToString(jcaSig)}"
            assertTrue("JDK 17 Ed25519 signature must verify under NativeSecurityBridge", NativeSecurityBridge.verifyFamilyGrant(payload, jcaV6))

            // Ensure PKCS8 import is referenced only if needed; verify legacy v5 read-only grace fallback.
            val legacyV5 = NativeSecurityBridge.signLegacyV5ForTest(payload)
            assertFalse(NativeSecurityBridge.isV6GrantSignature(legacyV5))
            assertEquals(64, legacyV5.length)
            assertTrue(NativeSecurityBridge.verifyFamilyGrant(payload, legacyV5))
            assertFalse(NativeSecurityBridge.verifyFamilyGrant("$payload-tampered", legacyV5))

            NativeSecurityBridge.allowLegacyV5Grace = false
            assertFalse(NativeSecurityBridge.verifyFamilyGrant(payload, legacyV5))
            assertTrue(NativeSecurityBridge.verifyFamilyGrant(payload, v6Sig))

            // Runtime integrity failure must fail closed for both v6 and v5.
            NativeSecurityBridge.allowLegacyV5Grace = true
            NativeSecurityBridge.installDelegate(
                object : NativeSecurityDelegate by originalDelegate {
                    override fun isRuntimeIntegrityValid(): Boolean = false
                }
            )
            assertEquals("", NativeSecurityBridge.signFamilyGrant(payload))
            assertFalse(NativeSecurityBridge.verifyFamilyGrant(payload, v6Sig))
            assertFalse(NativeSecurityBridge.verifyFamilyGrant(payload, legacyV5))
        } finally {
            NativeSecurityBridge.allowLegacyV5Grace = true
            NativeSecurityBridge.installDelegate(originalDelegate)
            NativeSecurityBridge.resetOwnerEd25519KeyPairForTest()
        }
    }
}
