package com.novo.drive.data.repository

import com.novo.drive.core.common.SafeLog
import com.novo.drive.core.common.bi
import com.novo.drive.core.crypto.ZeroKnowledgeVault
import com.novo.drive.core.network.FamilyMemberPolicy
import com.novo.drive.core.network.GeoAnalyticsClient
import com.novo.drive.core.network.GeoLocation
import com.novo.drive.core.network.KunjoUserDto
import com.novo.drive.core.network.Secrets
import com.novo.drive.core.network.SupabaseLookupResult
import com.novo.drive.core.network.SupabaseRegisterOutcome
import com.novo.drive.core.network.SupabaseRestClient
import com.novo.drive.core.network.UserCountSummary
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.domain.model.AppLanguage
import com.novo.drive.domain.repository.SettingsRepository
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

sealed interface KunjoAuthResult {
    data class Success(
        val username: String,
        val accountType: String,
        val decryptedSession: String?
    ) : KunjoAuthResult

    data class Error(val message: String) : KunjoAuthResult
}

sealed interface KunjoRestoreResult {
    data class Restored(val result: KunjoAuthResult.Success) : KunjoRestoreResult
    data object NotFound : KunjoRestoreResult
    data class Error(val message: String) : KunjoRestoreResult
}

class KunjoAuthRepository(
    private val settingsRepository: SettingsRepository,
    private val telegramClient: TelegramClient? = null
) {

    private suspend fun currentLang(): AppLanguage =
        settingsRepository.preferences.first().language

    internal fun formatRegisterFailure(
        outcome: SupabaseRegisterOutcome,
        cleanUser: String,
        lang: AppLanguage
    ): String = when (outcome) {
        is SupabaseRegisterOutcome.MissingConfiguration -> bi(
            "Cloud backend keys are missing in this build. Please update to the latest official release.",
            "এই বিল্ডে Supabase ক্লাউড কী যুক্ত নেই। অনুগ্রহ করে সর্বশেষ রিলিজ ইনস্টল করুন।",
            lang
        )
        is SupabaseRegisterOutcome.Conflict -> bi(
            "This username (@$cleanUser) is already taken! Please choose another unique username.",
            "এই ইউজারনেমটি (@$cleanUser) ইতিমধ্যে অন্য কেউ ব্যবহার করছেন! অন্য একটি ইউনিক ইউজারনেম দিন।",
            lang
        )
        is SupabaseRegisterOutcome.HttpFailure -> bi(
            "Could not save username to Supabase (HTTP ${outcome.code}). Check your connection and try again.",
            "Supabase ক্লাউডে ইউজারনেম সংরক্ষণ করা যায়নি (HTTP ${outcome.code})। ইন্টারনেট চেক করে আবার চেষ্টা করুন।",
            lang
        )
        is SupabaseRegisterOutcome.NetworkFailure -> bi(
            "Could not reach Supabase (${outcome.message}). Check your internet connection and try again.",
            "Supabase সার্ভারে সংযোগ করা যায়নি (${outcome.message})। ইন্টারনেট সংযোগ চেক করে আবার চেষ্টা করুন।",
            lang
        )
        is SupabaseRegisterOutcome.Success -> ""
    }

    private fun isOwnedByCurrentUser(
        existing: KunjoUserDto,
        currentLocalUser: String,
        telegramUserId: Long?,
        storageChannelId: Long?
    ): Boolean {
        val linkedTgId = existing.telegram_user_id?.takeIf { it > 0L }
        if (linkedTgId != null) {
            return telegramUserId != null && telegramUserId > 0L && linkedTgId == telegramUserId
        }
        // Password-protected accounts without a Telegram link cannot be reclaimed passwordlessly.
        if (existing.auth_hash.isNotBlank()) return false
        val cleanExisting = existing.username.trim().lowercase().removePrefix("@")
        val cleanLocal = currentLocalUser.trim().lowercase().removePrefix("@")
        if (cleanLocal.isNotBlank() && cleanExisting == cleanLocal) return true
        // Legacy migrated row without telegram_user_id yet: allow reclaim only on exact channel match
        return storageChannelId != null &&
            storageChannelId != 0L &&
            existing.primary_channel_id == storageChannelId
    }

    private fun hashesEqual(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8)
        )
    }

    private suspend fun finalizeUsernameAuth(
        cleanUser: String,
        existing: KunjoUserDto?,
        storageChannelId: Long?,
        telegramUserId: Long?,
        telegramUsername: String?,
        linkTelegram: suspend (String, Long, String?) -> Boolean
    ): KunjoAuthResult.Success {
        if (telegramUserId != null && telegramUserId > 0L) {
            if (
                existing == null ||
                existing.telegram_user_id == null ||
                existing.telegram_user_id == 0L ||
                !telegramUsername.isNullOrBlank()
            ) {
                val linked = linkTelegram(cleanUser, telegramUserId, telegramUsername)
                if (!linked) {
                    SafeLog.w("KunjoAuthRepository", "Could not persist Telegram link for @$cleanUser")
                }
            }
        }

        val resolvedAccountType = existing?.account_type?.ifBlank { "MAIN" } ?: "MAIN"
        var streamLimitMb = 0
        var canUpload = resolvedAccountType.equals("MAIN", ignoreCase = true)
        if (resolvedAccountType.equals("SUB", ignoreCase = true)) {
            streamLimitMb = 500
            canUpload = false
            val policyKey = existing?.id?.takeIf { it.isNotBlank() } ?: cleanUser
            SupabaseRestClient.getSubAccountPolicy(policyKey)?.let { policy ->
                streamLimitMb = policy.max_stream_size_mb
                canUpload = policy.can_upload
            }
        }
        settingsRepository.update { prefs ->
            prefs.copy(
                kunjoUsername = cleanUser,
                kunjoAccountType = resolvedAccountType,
                kunjoAuthHash = existing?.auth_hash.orEmpty(),
                kunjoMaxStreamSizeMb = streamLimitMb,
                kunjoCanUpload = canUpload,
                storageChatId = storageChannelId ?: existing?.primary_channel_id ?: prefs.storageChatId
            )
        }

        return KunjoAuthResult.Success(cleanUser, resolvedAccountType, null)
    }

    suspend fun restoreExistingAccount(
        telegramUserId: Long?,
        storageChannelId: Long? = null,
        telegramUsername: String? = null
    ): KunjoAuthResult? = (restoreExistingAccountDetailed(
        telegramUserId = telegramUserId,
        storageChannelId = storageChannelId,
        telegramUsername = telegramUsername
    ) as? KunjoRestoreResult.Restored)?.result

    suspend fun restoreExistingAccountDetailed(
        telegramUserId: Long?,
        storageChannelId: Long? = null,
        telegramUsername: String? = null
    ): KunjoRestoreResult = restoreExistingAccountDetailedWith(
        telegramUserId = telegramUserId,
        storageChannelId = storageChannelId,
        telegramUsername = telegramUsername,
        fetchByTelegramUserId = SupabaseRestClient::getUserByTelegramUserIdDetailed,
        fetchByPrimaryChannelId = SupabaseRestClient::getUserByPrimaryChannelIdDetailed,
        linkTelegram = SupabaseRestClient::linkTelegramUserId
    )

    internal suspend fun restoreExistingAccountWith(
        telegramUserId: Long?,
        storageChannelId: Long? = null,
        telegramUsername: String? = null,
        fetchByTelegramUserId: suspend (Long) -> KunjoUserDto?,
        fetchByPrimaryChannelId: suspend (Long) -> KunjoUserDto?,
        linkTelegram: suspend (String, Long, String?) -> Boolean
    ): KunjoAuthResult? {
        val detailed = restoreExistingAccountDetailedWith(
            telegramUserId = telegramUserId,
            storageChannelId = storageChannelId,
            telegramUsername = telegramUsername,
            fetchByTelegramUserId = { id ->
                fetchByTelegramUserId(id)?.let { SupabaseLookupResult.Found(it) }
                    ?: SupabaseLookupResult.NotFound
            },
            fetchByPrimaryChannelId = { ch ->
                fetchByPrimaryChannelId(ch)?.let { SupabaseLookupResult.Found(it) }
                    ?: SupabaseLookupResult.NotFound
            },
            linkTelegram = linkTelegram
        )
        return (detailed as? KunjoRestoreResult.Restored)?.result
    }

    internal suspend fun restoreExistingAccountDetailedWith(
        telegramUserId: Long?,
        storageChannelId: Long? = null,
        telegramUsername: String? = null,
        fetchByTelegramUserId: suspend (Long) -> SupabaseLookupResult<KunjoUserDto>,
        fetchByPrimaryChannelId: suspend (Long) -> SupabaseLookupResult<KunjoUserDto>,
        linkTelegram: suspend (String, Long, String?) -> Boolean
    ): KunjoRestoreResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val tgLookup = if (telegramUserId != null && telegramUserId > 0L) {
            fetchByTelegramUserId(telegramUserId)
        } else {
            SupabaseLookupResult.NotFound
        }
        val byTelegram = when (tgLookup) {
            is SupabaseLookupResult.Found -> tgLookup.value
            is SupabaseLookupResult.Error -> return@withContext KunjoRestoreResult.Error(
                bi(
                    "Could not verify existing account (${tgLookup.message}). Check your internet and tap Continue to retry.",
                    "পূর্বের অ্যাকাউন্ট যাচাই করা যায়নি (${tgLookup.message})। ইন্টারনেট চেক করে আবার চেষ্টা করুন।",
                    lang
                )
            )
            SupabaseLookupResult.NotFound -> null
        }
        val byChannel = if (byTelegram == null && storageChannelId != null && storageChannelId != 0L) {
            when (val chLookup = fetchByPrimaryChannelId(storageChannelId)) {
                is SupabaseLookupResult.Found -> chLookup.value.takeIf { candidate ->
                    val linkedId = candidate.telegram_user_id?.takeIf { it > 0L }
                    val matchesTg = linkedId == null ||
                        (telegramUserId != null && telegramUserId > 0L && linkedId == telegramUserId)
                    matchesTg && (candidate.auth_hash.isBlank() || linkedId != null)
                }
                is SupabaseLookupResult.Error -> return@withContext KunjoRestoreResult.Error(
                    bi(
                        "Could not check existing account (${chLookup.message}). Check your internet and tap Continue to retry.",
                        "পূর্বের অ্যাকাউন্ট পরীক্ষা করা যায়নি (${chLookup.message})। ইন্টারনেট চেক করে আবার চেষ্টা করুন।",
                        lang
                    )
                )
                SupabaseLookupResult.NotFound -> null
            }
        } else {
            null
        }
        val matched = byTelegram ?: byChannel ?: return@withContext KunjoRestoreResult.NotFound
        val cleanUser = matched.username.trim().lowercase().removePrefix("@")
        if (cleanUser.isBlank()) return@withContext KunjoRestoreResult.NotFound

        val restored = finalizeUsernameAuth(
            cleanUser = cleanUser,
            existing = matched,
            storageChannelId = storageChannelId,
            telegramUserId = telegramUserId,
            telegramUsername = telegramUsername,
            linkTelegram = linkTelegram
        )
        KunjoRestoreResult.Restored(restored)
    }

    suspend fun registerUsernameOnly(
        username: String,
        storageChannelId: Long? = null,
        telegramUserId: Long? = null,
        telegramUsername: String? = null
    ): KunjoAuthResult = registerUsernameOnlyWith(
        username = username,
        storageChannelId = storageChannelId,
        telegramUserId = telegramUserId,
        telegramUsername = telegramUsername,
        fetchByUsername = SupabaseRestClient::getUserByUsername,
        registerUser = SupabaseRestClient::registerUserDetailed,
        linkTelegram = SupabaseRestClient::linkTelegramUserId,
        fetchLocation = GeoAnalyticsClient::fetchCurrentLocation
    )

    internal suspend fun registerUsernameOnlyWith(
        username: String,
        storageChannelId: Long? = null,
        telegramUserId: Long? = null,
        telegramUsername: String? = null,
        fetchByUsername: suspend (String) -> KunjoUserDto?,
        registerUser: suspend (KunjoUserDto) -> SupabaseRegisterOutcome,
        linkTelegram: suspend (String, Long, String?) -> Boolean,
        fetchLocation: suspend () -> GeoLocation
    ): KunjoAuthResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val cleanUser = username.trim().lowercase().removePrefix("@")
        if (cleanUser.length < 3) {
            return@withContext KunjoAuthResult.Error(
                bi("Username must be at least 3 characters.", "ইউজারনেম সর্বনিম্ন ৩ অক্ষরের হতে হবে", lang)
            )
        }
        if (!cleanUser.matches(Regex("^[a-z0-9_]{3,20}$"))) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Username can only contain lowercase letters (a-z), numbers (0-9), and _.",
                    "ইউজারনেম শুধুমাত্র ছোট হাতের ইংরেজি অক্ষর (a-z), সংখ্যা (0-9) এবং _ হতে হবে",
                    lang
                )
            )
        }

        val existing = fetchByUsername(cleanUser)
        val currentLocalUser = settingsRepository.preferences.first().kunjoUsername
        if (existing != null && !isOwnedByCurrentUser(existing, currentLocalUser, telegramUserId, storageChannelId)) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "This username (@$cleanUser) is already taken! Please pick another unique username.",
                    "এই ইউজারনেমটি (@$cleanUser) ইতিমধ্যে অন্য কেউ ব্যবহার করছেন! অন্য একটি ইউনিক ইউজারনেম নির্বাচন করুন।",
                    lang
                )
            )
        }

        if (existing == null) {
            val location = fetchLocation()
            val validTgId = telegramUserId?.takeIf { it > 0L }
            val dto = KunjoUserDto(
                username = cleanUser,
                auth_hash = "",
                encrypted_session_blob = "",
                encryption_salt = "",
                iv_vector = "",
                primary_channel_id = storageChannelId,
                account_type = "MAIN",
                country = location.country,
                city = location.city,
                isp = location.isp,
                device_model = System.getProperty("os.name") ?: "Android",
                ip_address = validTgId?.let { SupabaseRestClient.encodeTelegramLinkMarker(it, telegramUsername) },
                app_version = Secrets.APP_VERSION,
                telegram_user_id = validTgId,
                telegram_linked_at = validTgId?.let { System.currentTimeMillis() }
            )
            val outcome = registerUser(dto)
            if (outcome !is SupabaseRegisterOutcome.Success) {
                return@withContext KunjoAuthResult.Error(formatRegisterFailure(outcome, cleanUser, lang))
            }
        }

        finalizeUsernameAuth(
            cleanUser = cleanUser,
            existing = existing,
            storageChannelId = storageChannelId,
            telegramUserId = telegramUserId,
            telegramUsername = telegramUsername,
            linkTelegram = linkTelegram
        )
    }

    suspend fun registerAccount(
        username: String,
        password: String,
        accountType: String = "MAIN",
        parentUsername: String? = null,
        sessionString: String? = null,
        storageChannelId: Long? = null,
        telegramUserId: Long? = null,
        telegramUsername: String? = null
    ): KunjoAuthResult = registerAccountWith(
        username = username,
        password = password,
        accountType = accountType,
        parentUsername = parentUsername,
        sessionString = sessionString,
        storageChannelId = storageChannelId,
        telegramUserId = telegramUserId,
        telegramUsername = telegramUsername
    )

    internal suspend fun registerAccountWith(
        username: String,
        password: String,
        accountType: String = "MAIN",
        parentUsername: String? = null,
        sessionString: String? = null,
        storageChannelId: Long? = null,
        telegramUserId: Long? = null,
        telegramUsername: String? = null,
        fetchByUsername: suspend (String) -> KunjoUserDto? = SupabaseRestClient::getUserByUsername,
        registerUser: suspend (KunjoUserDto) -> SupabaseRegisterOutcome = SupabaseRestClient::registerUserDetailed,
        linkTelegram: suspend (String, Long, String?) -> Boolean = SupabaseRestClient::linkTelegramUserId,
        fetchSubPolicy: suspend (String) -> FamilyMemberPolicy? = SupabaseRestClient::getSubAccountPolicy,
        fetchLocation: suspend () -> GeoLocation = GeoAnalyticsClient::fetchCurrentLocation
    ): KunjoAuthResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val cleanUser = username.trim().lowercase().removePrefix("@")
        if (cleanUser.length < 3) {
            return@withContext KunjoAuthResult.Error(
                bi("Username must be at least 3 characters.", "ইউজারনেম সর্বনিম্ন ৩ অক্ষরের হতে হবে", lang)
            )
        }
        if (!cleanUser.matches(Regex("^[a-z0-9_]{3,20}$"))) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Username can only contain lowercase letters (a-z), numbers (0-9), and _.",
                    "ইউজারনেম শুধুমাত্র ছোট হাতের ইংরেজি অক্ষর (a-z), সংখ্যা (0-9) এবং _ হতে হবে",
                    lang
                )
            )
        }
        if (password.length < 6) {
            return@withContext KunjoAuthResult.Error(
                bi("Password must be at least 6 characters.", "পাসওয়ার্ড সর্বনিম্ন ৬ অক্ষরের হতে হবে", lang)
            )
        }

        // Check uniqueness on Supabase Cloud
        val existing = fetchByUsername(cleanUser)
        if (existing != null) {
            val derivedCheck = runCatching {
                ZeroKnowledgeVault.deriveKeys(password.toCharArray(), existing.encryption_salt.ifBlank { null })
            }.getOrElse {
                return@withContext KunjoAuthResult.Error(
                    bi("Account security salt is invalid.", "অ্যাকাউন্টের নিরাপত্তা সল্ট ত্রুটিপূর্ণ।", lang)
                )
            }
            if (hashesEqual(derivedCheck.authHash, existing.auth_hash)) {
                // Existing account credentials verified - link and log in
                val validTgId = telegramUserId?.takeIf { it > 0L }
                if (validTgId != null &&
                    (existing.telegram_user_id == null || existing.telegram_user_id == 0L || !telegramUsername.isNullOrBlank())
                ) {
                    linkTelegram(cleanUser, validTgId, telegramUsername)
                }

                var decryptedSession: String? = null
                if (existing.encrypted_session_blob.isNotBlank() && existing.iv_vector.isNotBlank()) {
                    try {
                        val plain = ZeroKnowledgeVault.decrypt(
                            existing.encrypted_session_blob,
                            existing.iv_vector,
                            derivedCheck.encryptionKey
                        )
                        if (plain != "UNINITIALIZED") {
                            decryptedSession = plain
                        }
                    } catch (_: Throwable) {
                        // Session corrupt or tampered
                    }
                }

                val resolvedAccountType = existing.account_type.ifBlank { "MAIN" }
                var streamLimitMb = 0
                var canUpload = resolvedAccountType.equals("MAIN", ignoreCase = true)
                if (resolvedAccountType.equals("SUB", ignoreCase = true)) {
                    streamLimitMb = 500
                    canUpload = false
                    val policyKey = existing.id?.takeIf { it.isNotBlank() } ?: cleanUser
                    fetchSubPolicy(policyKey)?.let { policy ->
                        streamLimitMb = policy.max_stream_size_mb
                        canUpload = policy.can_upload
                    }
                }

                settingsRepository.update { prefs ->
                    prefs.copy(
                        kunjoUsername = cleanUser,
                        kunjoAccountType = resolvedAccountType,
                        kunjoAuthHash = derivedCheck.authHash,
                        kunjoMaxStreamSizeMb = streamLimitMb,
                        kunjoCanUpload = canUpload,
                        storageChatId = existing.primary_channel_id ?: storageChannelId ?: prefs.storageChatId
                    )
                }
                derivedCheck.wipe()
                return@withContext KunjoAuthResult.Success(
                    username = cleanUser,
                    accountType = resolvedAccountType,
                    decryptedSession = decryptedSession ?: sessionString
                )
            } else {
                derivedCheck.wipe()
                return@withContext KunjoAuthResult.Error(
                    bi(
                        "This username (@$cleanUser) is already registered. Enter the correct password if it belongs to you, or choose a different username.",
                        "এই ইউজারনেমটি (@$cleanUser) ইতিমধ্যে তৈরি করা আছে! এটি যদি আপনার অ্যাকাউন্ট হয় তবে সঠিক পাসওয়ার্ড দিন, অথবা অন্য একটি ইউনিক ইউজারনেম দিন।",
                        lang
                    )
                )
            }
        }

        // 1. Derive Keys (Key 1 for Auth, Key 2 for Session Encryption)
        val derived = ZeroKnowledgeVault.deriveKeys(password.toCharArray())

        // 2. Encrypt session if provided
        val encryptedPayload = if (!sessionString.isNullOrBlank()) {
            ZeroKnowledgeVault.encrypt(sessionString, derived.encryptionKey)
        } else {
            ZeroKnowledgeVault.encrypt("UNINITIALIZED", derived.encryptionKey)
        }

        // 3. Detect Geolocation silently
        val location = fetchLocation()

        val deviceModel = System.getProperty("os.name") ?: "Android"

        // 4. Construct DTO
        val validTgId = telegramUserId?.takeIf { it > 0L }
        val normalizedAccountType = accountType.uppercase(Locale.ROOT)
        val dto = KunjoUserDto(
            username = cleanUser,
            auth_hash = derived.authHash,
            encrypted_session_blob = encryptedPayload.ciphertextBase64,
            encryption_salt = derived.saltBase64,
            iv_vector = encryptedPayload.ivBase64,
            primary_channel_id = storageChannelId,
            account_type = normalizedAccountType,
            country = location.country,
            city = location.city,
            isp = location.isp,
            device_model = deviceModel,
            ip_address = validTgId?.let { SupabaseRestClient.encodeTelegramLinkMarker(it, telegramUsername) },
            app_version = Secrets.APP_VERSION,
            telegram_user_id = validTgId,
            telegram_linked_at = validTgId?.let { System.currentTimeMillis() }
        )

        // 5. Save to Supabase Cloud
        val outcome = registerUser(dto)
        if (outcome !is SupabaseRegisterOutcome.Success) {
            derived.wipe()
            return@withContext KunjoAuthResult.Error(formatRegisterFailure(outcome, cleanUser, lang))
        }

        if (validTgId != null) {
            linkTelegram(cleanUser, validTgId, telegramUsername)
        }

        val defaultStreamLimitMb = if (normalizedAccountType == "SUB") 500 else 0
        // 6. Update local user preferences
        settingsRepository.update { prefs ->
            prefs.copy(
                kunjoUsername = cleanUser,
                kunjoAccountType = normalizedAccountType,
                kunjoAuthHash = derived.authHash,
                kunjoMaxStreamSizeMb = defaultStreamLimitMb,
                kunjoCanUpload = (normalizedAccountType == "MAIN"),
                storageChatId = storageChannelId ?: prefs.storageChatId
            )
        }

        derived.wipe()
        KunjoAuthResult.Success(
            username = cleanUser,
            accountType = normalizedAccountType,
            decryptedSession = sessionString
        )
    }

    suspend fun loginWithPassword(
        username: String,
        password: String
    ): KunjoAuthResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val cleanUser = username.trim().lowercase().removePrefix("@")
        if (cleanUser.isBlank() || password.isBlank()) {
            return@withContext KunjoAuthResult.Error(
                bi("Both username and password are required.", "ইউজারনেম এবং পাসওয়ার্ড দুটোই প্রয়োজন", lang)
            )
        }

        // 1. Fetch from Supabase (Pure online-only authentication)
        val remoteUser = SupabaseRestClient.getUserByUsername(cleanUser)
            ?: return@withContext KunjoAuthResult.Error(
                bi(
                    "Account not found. Check your username or internet connection.",
                    "অ্যাকাউন্ট খুঁজে পাওয়া যায়নি! ইউজারনেম ঠিক আছে কিনা বা ইন্টারনেট কানেকশন চেক করুন।",
                    lang
                )
            )

        val authHashToCheck = remoteUser.auth_hash
        val saltToCheck = remoteUser.encryption_salt
        if (authHashToCheck.isBlank() || saltToCheck.isBlank()) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "This account uses Telegram sign-in and has no password configured yet. Sign in via Telegram or reset your password first.",
                    "এই অ্যাকাউন্টটি টেলিগ্রাম-ভিত্তিক এবং এখনো পাসওয়ার্ড সেট করা হয়নি। টেলিগ্রাম দিয়ে লগইন করুন অথবা পাসওয়ার্ড সেট করুন।",
                    lang
                )
            )
        }
        val encryptedBlob = remoteUser.encrypted_session_blob
        val ivVector = remoteUser.iv_vector
        val accountType = remoteUser.account_type
        val channelId = remoteUser.primary_channel_id

        // 2. Derive key locally using remote salt
        val derived = runCatching {
            ZeroKnowledgeVault.deriveKeys(password.toCharArray(), saltToCheck)
        }.getOrElse {
            return@withContext KunjoAuthResult.Error(
                bi("Account encryption salt is invalid.", "অ্যাকাউন্টের এনক্রিপশন সল্ট ত্রুটিপূর্ণ।", lang)
            )
        }

        // 3. Verify Auth Hash
        if (!hashesEqual(derived.authHash, authHashToCheck)) {
            derived.wipe()
            return@withContext KunjoAuthResult.Error(
                bi("Incorrect password. Please try again.", "ভুল পাসওয়ার্ড! পুনরায় চেষ্টা করুন।", lang)
            )
        }

        // 4. Decrypt session if available
        var decryptedSession: String? = null
        if (encryptedBlob.isNotBlank() && ivVector.isNotBlank()) {
            try {
                val plain = ZeroKnowledgeVault.decrypt(encryptedBlob, ivVector, derived.encryptionKey)
                if (plain != "UNINITIALIZED") {
                    decryptedSession = plain
                }
            } catch (_: Throwable) {
                // Session corrupt or tampered
            }
        }

        // 5. Sub-account policy enforcement (Stream size limit)
        var streamSizeLimitMb = 0
        var canUpload = true
        if (accountType.equals("SUB", ignoreCase = true)) {
            streamSizeLimitMb = 500 // default 500MB limit for sub-accounts
            canUpload = false
            val userId = remoteUser.id
            if (!userId.isNullOrBlank()) {
                val policy = SupabaseRestClient.getSubAccountPolicy(userId)
                if (policy != null) {
                    streamSizeLimitMb = policy.max_stream_size_mb
                    canUpload = policy.can_upload
                }
            }
        }

        // 6. Save verified state to local settings (keep existing onboardingComplete until TDLib session check)
        settingsRepository.update { prefs ->
            prefs.copy(
                kunjoUsername = cleanUser,
                kunjoAccountType = accountType,
                kunjoAuthHash = derived.authHash,
                kunjoMaxStreamSizeMb = streamSizeLimitMb,
                kunjoCanUpload = canUpload,
                storageChatId = channelId ?: prefs.storageChatId
            )
        }

        derived.wipe()
        KunjoAuthResult.Success(
            username = cleanUser,
            accountType = accountType,
            decryptedSession = decryptedSession
        )
    }

    suspend fun resetPassword(
        username: String,
        newPassword: String,
        freshSessionString: String,
        verifiedTelegramUserId: Long? = null
    ): KunjoAuthResult = resetPasswordVerified(
        username = username,
        newPassword = newPassword,
        freshSessionString = freshSessionString,
        verifiedTelegramUserId = verifiedTelegramUserId,
        fetchUser = SupabaseRestClient::getUserByUsername,
        updateCredentials = { user, hash, blob, iv, channelId, salt ->
            SupabaseRestClient.updateSessionCredentials(
                username = user,
                authHash = hash,
                encryptedBlob = blob,
                ivVector = iv,
                primaryChannelId = channelId,
                encryptionSalt = salt,
                verifiedTelegramUserId = verifiedTelegramUserId
            )
        }
    )

    internal suspend fun resetPasswordVerified(
        username: String,
        newPassword: String,
        freshSessionString: String,
        verifiedTelegramUserId: Long?,
        fetchUser: suspend (String) -> KunjoUserDto?,
        updateCredentials: suspend (String, String, String, String, Long?, String?) -> Boolean,
        fetchSubPolicy: suspend (String) -> FamilyMemberPolicy? = SupabaseRestClient::getSubAccountPolicy
    ): KunjoAuthResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val cleanUser = username.trim().lowercase().removePrefix("@")
        if (cleanUser.length < 3) {
            return@withContext KunjoAuthResult.Error(bi("Enter a valid username.", "সঠিক ইউজারনেম দিন", lang))
        }
        if (newPassword.length < 6) {
            return@withContext KunjoAuthResult.Error(
                bi("New password must be at least 6 characters.", "নতুন পাসওয়ার্ড সর্বনিম্ন ৬ অক্ষরের হতে হবে", lang)
            )
        }
        if (verifiedTelegramUserId == null || verifiedTelegramUserId == 0L) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Telegram OTP verification is required for security.",
                    "নিরাপত্তার স্বার্থে টেলিগ্রাম ওটিপি ভেরিফিকেশন আবশ্যক।",
                    lang
                )
            )
        }

        val existing = fetchUser(cleanUser)
            ?: return@withContext KunjoAuthResult.Error(bi("Account not found.", "অ্যাকাউন্ট খুঁজে পাওয়া যায়নি।", lang))

        if (existing.telegram_user_id == null || existing.telegram_user_id == 0L) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "No verified Telegram ID is linked to this account, so password reset is unavailable.",
                    "এই অ্যাকাউন্টে ভেরিফাইড টেলিগ্রাম আইডি যুক্ত নেই, তাই পাসওয়ার্ড রিসেট করা যাবে না।",
                    lang
                )
            )
        }
        if (existing.telegram_user_id != verifiedTelegramUserId) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "The verified Telegram account does not match @$cleanUser.",
                    "ভেরিফাইড টেলিগ্রাম অ্যাকাউন্টটি এই ইউজারনেমের (@$cleanUser) সাথে মিলছে না!",
                    lang
                )
            )
        }

        val derived = ZeroKnowledgeVault.deriveKeys(newPassword.toCharArray())
        val sessionPayload = freshSessionString.ifBlank { "UNINITIALIZED" }
        val encryptedPayload = ZeroKnowledgeVault.encrypt(sessionPayload, derived.encryptionKey)

        val success = updateCredentials(
            cleanUser,
            derived.authHash,
            encryptedPayload.ciphertextBase64,
            encryptedPayload.ivBase64,
            null,
            derived.saltBase64
        )

        if (!success) {
            derived.wipe()
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Could not update password in the cloud. Check your internet connection or username.",
                    "ক্লাউডে পাসওয়ার্ড আপডেট করা যায়নি। ইন্টারনেট সংযোগ বা ইউজারনেম যাচাই করে আবার চেষ্টা করুন।",
                    lang
                )
            )
        }

        val accountType = existing.account_type.ifBlank { "MAIN" }
        var streamLimitMb = 0
        var canUpload = accountType.equals("MAIN", ignoreCase = true)
        if (accountType.equals("SUB", ignoreCase = true)) {
            streamLimitMb = 500
            canUpload = false
            val policyKey = existing.id?.takeIf { it.isNotBlank() } ?: cleanUser
            fetchSubPolicy(policyKey)?.let { policy ->
                streamLimitMb = policy.max_stream_size_mb
                canUpload = policy.can_upload
            }
        }
        settingsRepository.update { prefs ->
            prefs.copy(
                kunjoUsername = cleanUser,
                kunjoAccountType = accountType,
                kunjoAuthHash = derived.authHash,
                kunjoMaxStreamSizeMb = streamLimitMb,
                kunjoCanUpload = canUpload,
                storageChatId = existing.primary_channel_id ?: prefs.storageChatId
            )
        }

        derived.wipe()
        KunjoAuthResult.Success(cleanUser, accountType, freshSessionString.ifBlank { null })
    }

    suspend fun updateUsername(
        currentUsername: String,
        newUsername: String,
        telegramUserId: Long? = null
    ): KunjoAuthResult = updateUsernameWith(
        currentUsername = currentUsername,
        newUsername = newUsername,
        telegramUserId = telegramUserId,
        fetchByUsername = SupabaseRestClient::getUserByUsername,
        performUpdate = SupabaseRestClient::updateUsername
    )

    internal suspend fun updateUsernameWith(
        currentUsername: String,
        newUsername: String,
        telegramUserId: Long? = null,
        fetchByUsername: suspend (String) -> KunjoUserDto?,
        performUpdate: suspend (String, String, String?, Long?) -> Boolean
    ): KunjoAuthResult = withContext(Dispatchers.IO) {
        val lang = currentLang()
        val cleanCurrent = currentUsername.trim().lowercase().removePrefix("@")
        val cleanNew = newUsername.trim().lowercase().removePrefix("@")
        val localPrefs = settingsRepository.preferences.first()
        val currentAccountType = localPrefs.kunjoAccountType.ifBlank { "MAIN" }

        if (cleanNew == cleanCurrent) {
            return@withContext KunjoAuthResult.Success(cleanNew, currentAccountType, null)
        }
        if (cleanNew.length < 3) {
            return@withContext KunjoAuthResult.Error(
                bi("Username must be at least 3 characters.", "ইউজারনেম সর্বনিম্ন ৩ অক্ষরের হতে হবে", lang)
            )
        }
        if (!cleanNew.matches(Regex("^[a-z0-9_]{3,20}$"))) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Username can only contain lowercase letters (a-z), numbers (0-9), and _.",
                    "ইউজারনেম শুধুমাত্র ছোট হাতের ইংরেজি অক্ষর (a-z), সংখ্যা (0-9) এবং _ হতে হবে",
                    lang
                )
            )
        }

        // Check uniqueness on Supabase
        val existing = fetchByUsername(cleanNew)
        if (existing != null) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "This username (@$cleanNew) is already taken! Please choose another name.",
                    "এই ইউজারনেমটি (@$cleanNew) ইতিমধ্যে অন্য কেউ ব্যবহার করছেন! অন্য একটি নাম পছন্দ করুন।",
                    lang
                )
            )
        }

        val resolvedTelegramUserId = telegramUserId?.takeIf { it > 0L }
            ?: runCatching { telegramClient?.getCurrentUser()?.id }.getOrNull()?.takeIf { it > 0L }
        val success = performUpdate(
            cleanCurrent,
            cleanNew,
            localPrefs.kunjoAuthHash,
            resolvedTelegramUserId
        )
        if (!success) {
            return@withContext KunjoAuthResult.Error(
                bi(
                    "Could not update username in the cloud. Check your internet connection.",
                    "ক্লাউডে ইউজারনেম পরিবর্তন করা সম্ভব হয়নি। ইন্টারনেট চেক করুন।",
                    lang
                )
            )
        }

        settingsRepository.update { prefs ->
            prefs.copy(kunjoUsername = cleanNew)
        }
        KunjoAuthResult.Success(cleanNew, currentAccountType, null)
    }

    suspend fun fetchAdminTelemetry(): UserCountSummary = SupabaseRestClient.fetchUserCounts()
}
