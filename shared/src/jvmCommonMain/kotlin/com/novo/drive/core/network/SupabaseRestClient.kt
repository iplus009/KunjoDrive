package com.novo.drive.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

@Serializable
data class KunjoUserDto(
    val id: String? = null,
    val username: String,
    val auth_hash: String,
    val encrypted_session_blob: String,
    val encryption_salt: String,
    val iv_vector: String,
    val primary_channel_id: Long? = null,
    val account_type: String = "MAIN",
    val country: String = "Unknown",
    val city: String = "Unknown",
    val isp: String = "Unknown",
    val device_model: String = "Unknown",
    val ip_address: String? = null,
    val app_version: String = Secrets.APP_VERSION,
    val telegram_user_id: Long? = null,
    val telegram_linked_at: Long? = null,
    val last_seen_at: Long? = null
)

@Serializable
private data class KunjoUserCreateRequest(
    val username: String,
    val auth_hash: String,
    val encrypted_session_blob: String,
    val encryption_salt: String,
    val iv_vector: String,
    val primary_channel_id: Long? = null,
    val account_type: String = "MAIN",
    val country: String = "Unknown",
    val city: String = "Unknown",
    val isp: String = "Unknown",
    val device_model: String = "Unknown",
    val ip_address: String? = null,
    val app_version: String = Secrets.APP_VERSION,
    val telegram_user_id: Long? = null,
    val telegram_linked_at: Long? = null
)

@Serializable
private data class KunjoUserLegacyCreateRequest(
    val username: String,
    val auth_hash: String,
    val encrypted_session_blob: String,
    val encryption_salt: String,
    val iv_vector: String,
    val primary_channel_id: Long? = null,
    val account_type: String = "MAIN",
    val country: String = "Unknown",
    val city: String = "Unknown",
    val isp: String = "Unknown",
    val device_model: String = "Unknown",
    val ip_address: String? = null,
    val app_version: String = Secrets.APP_VERSION
)

@Serializable
private data class UpdateUsernameRpcRequest(
    val p_old_username: String,
    val p_new_username: String,
    val p_auth_hash: String? = null,
    val p_telegram_user_id: Long? = null
)

@Serializable
private data class SessionCredentialPatch(
    val auth_hash: String,
    val encrypted_session_blob: String,
    val iv_vector: String,
    val encryption_salt: String? = null
)

@Serializable
private data class SessionCredentialWithChannelPatch(
    val auth_hash: String,
    val encrypted_session_blob: String,
    val iv_vector: String,
    val encryption_salt: String? = null,
    val primary_channel_id: Long
)

@Serializable
private data class UsernamePatch(
    val username: String
)

@Serializable
private data class TelegramLinkPatch(
    val telegram_user_id: Long,
    val telegram_linked_at: Long
)

@Serializable
private data class IpAddressTelegramLinkPatch(
    val ip_address: String
)

@Serializable
private data class LastSeenPatch(
    val last_seen_at: Long
)

data class UserCountSummary(
    val totalUsers: Int = 0,
    val mainUsers: Int = 0,
    val subUsers: Int = 0,
    val isUnavailable: Boolean = false
)

data class CountryCount(
    val country: String,
    val count: Int
)

@Serializable
data class FamilyMemberPolicy(
    val max_stream_size_mb: Int = 500,
    val can_upload: Boolean = false,
    val allowed_folder: String = "FAMILY"
)

sealed interface SupabaseRegisterOutcome {
    data object Success : SupabaseRegisterOutcome
    data object MissingConfiguration : SupabaseRegisterOutcome
    data object Conflict : SupabaseRegisterOutcome
    data class HttpFailure(val code: Int, val detail: String) : SupabaseRegisterOutcome
    data class NetworkFailure(val message: String) : SupabaseRegisterOutcome
}

sealed interface SupabaseLookupResult<out T> {
    data class Found<T>(val value: T) : SupabaseLookupResult<T>
    data object NotFound : SupabaseLookupResult<Nothing>
    data class Error(val message: String) : SupabaseLookupResult<Nothing>
}

internal enum class PatchOutcome {
    Updated,
    RejectedOrNotFound,
    MissingColumn,
    Failed
}

/**
 * Client-side PostgREST wrapper for Kunjo Drive account metadata.
 *
 * Security note: This client authenticates using the app-bundled Supabase anon key (`Secrets.SUPABASE_KEY`).
 * Client-side query filters and RPC proofs below are defense-in-depth; production security requires
 * matching Supabase Row-Level Security (RLS) policies and `SECURITY DEFINER` RPC functions on the
 * backend to enforce ownership and block arbitrary direct table mutations.
 */
object SupabaseRestClient {

    private val BASE_URL get() = Secrets.SUPABASE_URL
    private val API_KEY get() = Secrets.SUPABASE_KEY

    private val isConfigured get() = BASE_URL.isNotBlank() && API_KEY.isNotBlank()

    // Only select columns required by authentication/account restoration flows (omit geo/device telemetry).
    internal const val AUTH_USER_SELECT_COLUMNS =
        "id,username,auth_hash,encrypted_session_blob,encryption_salt,iv_vector," +
            "primary_channel_id,account_type,ip_address,telegram_user_id,telegram_linked_at"

    internal const val LEGACY_AUTH_USER_SELECT_COLUMNS =
        "id,username,auth_hash,encrypted_session_blob,encryption_salt,iv_vector," +
            "primary_channel_id,account_type,ip_address"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val patchJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private fun normalizeUsername(raw: String): String =
        raw.trim().lowercase().removePrefix("@")

    internal fun encodeSessionCredentialPatch(
        authHash: String,
        encryptedBlob: String,
        ivVector: String,
        primaryChannelId: Long?,
        encryptionSalt: String?
    ): String = if (primaryChannelId != null) {
        patchJson.encodeToString(
            SessionCredentialWithChannelPatch(
                auth_hash = authHash,
                encrypted_session_blob = encryptedBlob,
                iv_vector = ivVector,
                encryption_salt = encryptionSalt?.takeIf { it.isNotBlank() },
                primary_channel_id = primaryChannelId
            )
        )
    } else {
        patchJson.encodeToString(
            SessionCredentialPatch(
                auth_hash = authHash,
                encrypted_session_blob = encryptedBlob,
                iv_vector = ivVector,
                encryption_salt = encryptionSalt?.takeIf { it.isNotBlank() }
            )
        )
    }

    internal fun isMissingTelegramColumnError(result: SupabaseLookupResult<*>): Boolean =
        result is SupabaseLookupResult.Error &&
            result.message.startsWith("HTTP 400") &&
            (
                result.message.contains("telegram_user_id", ignoreCase = true) ||
                    result.message.contains("telegram_linked_at", ignoreCase = true)
                )

    internal inline fun fetchWithLegacySelectFallback(
        fetch: (selectCols: String) -> SupabaseLookupResult<KunjoUserDto>
    ): SupabaseLookupResult<KunjoUserDto> {
        val primary = fetch(AUTH_USER_SELECT_COLUMNS)
        return if (isMissingTelegramColumnError(primary)) {
            fetch(LEGACY_AUTH_USER_SELECT_COLUMNS)
        } else {
            primary
        }
    }

    internal fun combineTelegramLookupResults(
        primary: SupabaseLookupResult<KunjoUserDto>,
        fallback: SupabaseLookupResult<KunjoUserDto>
    ): SupabaseLookupResult<KunjoUserDto> = when {
        primary is SupabaseLookupResult.Found -> primary
        fallback is SupabaseLookupResult.Found -> fallback
        primary is SupabaseLookupResult.NotFound && fallback is SupabaseLookupResult.NotFound ->
            SupabaseLookupResult.NotFound
        // Allow legacy tables lacking the telegram_user_id / telegram_linked_at column (HTTP 400 mentioning it)
        // to resolve cleanly as NotFound when the ip_address fallback finds no row.
        fallback is SupabaseLookupResult.NotFound &&
            isMissingTelegramColumnError(primary) ->
            SupabaseLookupResult.NotFound
        primary is SupabaseLookupResult.Error -> primary
        else -> fallback
    }

    private fun openConnection(endpoint: String, method: String): HttpURLConnection {
        val url = URI("$BASE_URL$endpoint").toURL()
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.requestMethod = method
        conn.setRequestProperty("apikey", API_KEY)
        conn.setRequestProperty("Authorization", "Bearer $API_KEY")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        return conn
    }

    private fun KunjoUserDto.withResolvedTelegramUserId(): KunjoUserDto {
        if (telegram_user_id != null && telegram_user_id > 0L) return this
        val (markerId, _) = decodeTelegramLinkMarker(ip_address)
        return if (markerId > 0L) copy(telegram_user_id = markerId) else this
    }

    private fun fetchFirstUserDetailed(endpoint: String): SupabaseLookupResult<KunjoUserDto> {
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection(endpoint, "GET")
            val code = conn.responseCode
            if (code == 200) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val user = json.decodeFromString<List<KunjoUserDto>>(responseText)
                    .firstOrNull()
                    ?.withResolvedTelegramUserId()
                if (user != null) SupabaseLookupResult.Found(user) else SupabaseLookupResult.NotFound
            } else {
                val err = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }
                    .getOrNull()
                    .orEmpty()
                SupabaseLookupResult.Error("HTTP $code ${err.take(120)}".trim())
            }
        } catch (t: Throwable) {
            SupabaseLookupResult.Error(t.message ?: t::class.simpleName.orEmpty())
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun getUserByUsername(username: String): KunjoUserDto? = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext null
        val cleanUser = normalizeUsername(username)
        if (cleanUser.isBlank()) return@withContext null
        val encodedUsername = URLEncoder.encode(cleanUser, "UTF-8")
        (fetchWithLegacySelectFallback { cols ->
            fetchFirstUserDetailed("/kunjo_users?username=eq.$encodedUsername&select=$cols")
        } as? SupabaseLookupResult.Found)?.value
    }

    suspend fun getUserByTelegramUserIdDetailed(telegramUserId: Long): SupabaseLookupResult<KunjoUserDto> =
        withContext(Dispatchers.IO) {
            if (!isConfigured) return@withContext SupabaseLookupResult.Error("Cloud backend is not configured.")
            if (telegramUserId <= 0L) return@withContext SupabaseLookupResult.NotFound
            val primary = fetchFirstUserDetailed(
                "/kunjo_users?telegram_user_id=eq.$telegramUserId&select=$AUTH_USER_SELECT_COLUMNS&limit=1"
            )
            if (primary is SupabaseLookupResult.Found) return@withContext primary
            val fallback = fetchWithLegacySelectFallback { cols ->
                fetchFirstUserDetailed(
                    "/kunjo_users?ip_address=like.${URLEncoder.encode("tg:$telegramUserId:*", "UTF-8")}&select=$cols&limit=1"
                )
            }
            combineTelegramLookupResults(primary, fallback)
        }

    suspend fun getUserByTelegramUserId(telegramUserId: Long): KunjoUserDto? =
        (getUserByTelegramUserIdDetailed(telegramUserId) as? SupabaseLookupResult.Found)?.value

    suspend fun getUserByPrimaryChannelIdDetailed(channelId: Long): SupabaseLookupResult<KunjoUserDto> =
        withContext(Dispatchers.IO) {
            if (!isConfigured) return@withContext SupabaseLookupResult.Error("Cloud backend is not configured.")
            if (channelId == 0L) return@withContext SupabaseLookupResult.NotFound
            // Telegram supergroup/channel IDs are negative; only 0L is invalid.
            fetchWithLegacySelectFallback { cols ->
                fetchFirstUserDetailed(
                    "/kunjo_users?primary_channel_id=eq.$channelId&account_type=eq.MAIN&order=id.desc&select=$cols&limit=1"
                )
            }
        }

    suspend fun getUserByPrimaryChannelId(channelId: Long): KunjoUserDto? =
        (getUserByPrimaryChannelIdDetailed(channelId) as? SupabaseLookupResult.Found)?.value

    suspend fun registerUser(user: KunjoUserDto): Boolean =
        registerUserDetailed(user) is SupabaseRegisterOutcome.Success

    internal fun parseRegisterResponse(code: Int, errorBody: String): SupabaseRegisterOutcome = when {
        code in 200..204 -> SupabaseRegisterOutcome.Success
        code == 409 -> SupabaseRegisterOutcome.Conflict
        else -> SupabaseRegisterOutcome.HttpFailure(code, errorBody.take(160))
    }

    private fun postCreateUser(payload: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection("/kunjo_users", "POST")
            conn.setRequestProperty("Prefer", "return=representation")
            conn.doOutput = true
            conn.outputStream.bufferedWriter().use { it.write(payload) }
            val code = conn.responseCode
            val errText = if (code in 200..204 || code == 409) {
                ""
            } else {
                runCatching {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull().orEmpty()
            }
            code to errText
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun registerUserDetailed(user: KunjoUserDto): SupabaseRegisterOutcome = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext SupabaseRegisterOutcome.MissingConfiguration
        try {
            val cleanUser = user.username.trim().lowercase().removePrefix("@")
            val createPayload = KunjoUserCreateRequest(
                username = cleanUser,
                auth_hash = user.auth_hash,
                encrypted_session_blob = user.encrypted_session_blob,
                encryption_salt = user.encryption_salt,
                iv_vector = user.iv_vector,
                primary_channel_id = user.primary_channel_id,
                account_type = user.account_type,
                country = user.country,
                city = user.city,
                isp = user.isp,
                device_model = user.device_model,
                ip_address = user.ip_address,
                app_version = Secrets.APP_VERSION,
                telegram_user_id = user.telegram_user_id,
                telegram_linked_at = user.telegram_linked_at
            )
            var (code, errText) = postCreateUser(json.encodeToString(createPayload))
            if (code == 400 && (user.telegram_user_id != null || user.telegram_linked_at != null)) {
                val legacyPayload = KunjoUserLegacyCreateRequest(
                    username = cleanUser,
                    auth_hash = user.auth_hash,
                    encrypted_session_blob = user.encrypted_session_blob,
                    encryption_salt = user.encryption_salt,
                    iv_vector = user.iv_vector,
                    primary_channel_id = user.primary_channel_id,
                    account_type = user.account_type,
                    country = user.country,
                    city = user.city,
                    isp = user.isp,
                    device_model = user.device_model,
                    ip_address = user.ip_address,
                    app_version = Secrets.APP_VERSION
                )
                val retry = postCreateUser(json.encodeToString(legacyPayload))
                code = retry.first
                errText = retry.second
            }
            parseRegisterResponse(code, errText)
        } catch (t: Throwable) {
            SupabaseRegisterOutcome.NetworkFailure(t.message ?: t::class.simpleName.orEmpty())
        }
    }

    private fun patchHeaders(preferRepresentation: Boolean = true): Map<String, String> = buildMap {
        put("apikey", API_KEY)
        put("Authorization", "Bearer $API_KEY")
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        if (preferRepresentation) put("Prefer", "return=representation")
    }

    suspend fun updateSessionCredentials(
        username: String,
        authHash: String,
        encryptedBlob: String,
        ivVector: String,
        primaryChannelId: Long?,
        encryptionSalt: String? = null,
        expectedCurrentAuthHash: String? = null,
        verifiedTelegramUserId: Long? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext false
        updateSessionCredentialsWith(
            username = username,
            authHash = authHash,
            encryptedBlob = encryptedBlob,
            ivVector = ivVector,
            primaryChannelId = primaryChannelId,
            encryptionSalt = encryptionSalt,
            expectedCurrentAuthHash = expectedCurrentAuthHash,
            verifiedTelegramUserId = verifiedTelegramUserId,
            executePatch = ::patchOutcome
        )
    }

    internal fun updateSessionCredentialsWith(
        username: String,
        authHash: String,
        encryptedBlob: String,
        ivVector: String,
        primaryChannelId: Long?,
        encryptionSalt: String? = null,
        expectedCurrentAuthHash: String? = null,
        verifiedTelegramUserId: Long? = null,
        executePatch: (endpoint: String, payload: String) -> PatchOutcome
    ): Boolean {
        val cleanUser = normalizeUsername(username)
        if (cleanUser.isBlank() || authHash.isBlank()) return false
        val validExpectedHash = expectedCurrentAuthHash?.takeIf { it.isNotBlank() }
        val validTelegramId = verifiedTelegramUserId?.takeIf { it > 0L }
        // Fail closed: require at least one ownership proof filter.
        if (validExpectedHash == null && validTelegramId == null) return false

        val encodedUsername = URLEncoder.encode(cleanUser, "UTF-8")
        val updatePayload = encodeSessionCredentialPatch(
            authHash = authHash,
            encryptedBlob = encryptedBlob,
            ivVector = ivVector,
            primaryChannelId = primaryChannelId,
            encryptionSalt = encryptionSalt
        )
        val filter = buildString {
            append("/kunjo_users?username=eq.")
            append(encodedUsername)
            if (validExpectedHash != null) {
                append("&auth_hash=eq.")
                append(URLEncoder.encode(validExpectedHash, "UTF-8"))
            }
            if (validTelegramId != null) {
                append("&telegram_user_id=eq.")
                append(validTelegramId)
            }
        }
        return when (executePatch(filter, updatePayload)) {
            PatchOutcome.Updated -> true
            PatchOutcome.MissingColumn -> if (validTelegramId != null) {
                val legacyFilter = buildString {
                    append("/kunjo_users?username=eq.")
                    append(encodedUsername)
                    if (validExpectedHash != null) {
                        append("&auth_hash=eq.")
                        append(URLEncoder.encode(validExpectedHash, "UTF-8"))
                    }
                    append("&ip_address=like.")
                    append(URLEncoder.encode("tg:$validTelegramId:*", "UTF-8"))
                }
                executePatch(legacyFilter, updatePayload) == PatchOutcome.Updated
            } else {
                false
            }
            PatchOutcome.RejectedOrNotFound,
            PatchOutcome.Failed -> false
        }
    }

    suspend fun updateUsername(
        oldUsername: String,
        newUsername: String,
        authHash: String? = null,
        telegramUserId: Long? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext false
        val cleanOld = normalizeUsername(oldUsername)
        val cleanNew = normalizeUsername(newUsername)
        if (cleanOld.isBlank() || cleanNew.isBlank()) return@withContext false
        val validAuthHash = authHash?.takeIf { it.isNotBlank() }
        val validTelegramId = telegramUserId?.takeIf { it > 0L }
        // Require at least one ownership proof; never fall back to an unauthenticated direct PATCH.
        if (validAuthHash == null && validTelegramId == null) return@withContext false
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("/rpc/update_kunjo_username", "POST")
            conn.doOutput = true
            val rpcPayload = json.encodeToString(
                UpdateUsernameRpcRequest(
                    p_old_username = cleanOld,
                    p_new_username = cleanNew,
                    p_auth_hash = validAuthHash,
                    p_telegram_user_id = validTelegramId
                )
            )
            conn.outputStream.bufferedWriter().use { it.write(rpcPayload) }
            val code = conn.responseCode
            if (code in 200..299) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                return@withContext resp == "true"
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchExactCount(endpoint: String): Int? {
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection(endpoint, "GET")
            conn.setRequestProperty("Prefer", "count=exact")
            conn.setRequestProperty("Range", "0-0")
            val code = conn.responseCode
            if (code in 200..299 || code == 206 || code == 416) {
                val range = conn.getHeaderField("Content-Range")
                range?.substringAfter('/')?.toIntOrNull()
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchUserCounts(): UserCountSummary = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext UserCountSummary(isUnavailable = true)
        val total = fetchExactCount("/kunjo_users?select=id")
            ?: return@withContext UserCountSummary(isUnavailable = true)
        val main = fetchExactCount("/kunjo_users?select=id&account_type=eq.MAIN") ?: 0
        val sub = fetchExactCount("/kunjo_users?select=id&account_type=eq.SUB") ?: (total - main).coerceAtLeast(0)
        UserCountSummary(
            totalUsers = total,
            mainUsers = main,
            subUsers = sub,
            isUnavailable = false
        )
    }

    suspend fun fetchTopCountries(limit: Int = 5): List<CountryCount> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext emptyList()
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("/kunjo_users?select=country", "GET")
            if (conn.responseCode == 200) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val root = json.parseToJsonElement(responseText).jsonArray
                val counts = linkedMapOf<String, Int>()
                for (item in root) {
                    val raw = item.jsonObject["country"]?.jsonPrimitive?.contentOrNull?.trim()
                    val normalized = if (raw.isNullOrBlank()) "Unknown" else raw
                    counts[normalized] = (counts[normalized] ?: 0) + 1
                }
                return@withContext counts.entries
                    .sortedByDescending { it.value }
                    .take(limit)
                    .map { CountryCount(it.key, it.value) }
            }
        } catch (_: Throwable) {
            // Offline / unreachable
        } finally {
            conn?.disconnect()
        }
        emptyList()
    }

    suspend fun getSubAccountPolicy(memberUserId: String): FamilyMemberPolicy? = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            val encodedMemberId = URLEncoder.encode(memberUserId.trim(), "UTF-8")
            conn = openConnection("/kunjo_family_members?member_user_id=eq.$encodedMemberId&select=*", "GET")
            if (conn.responseCode == 200) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val array = json.parseToJsonElement(responseText).jsonArray
                val first = array.firstOrNull()?.jsonObject ?: return@withContext null
                val maxMb = first["max_stream_size_mb"]?.jsonPrimitive?.intOrNull ?: 500
                val canUpload = first["can_upload"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                val folder = first["allowed_folder"]?.jsonPrimitive?.contentOrNull ?: "FAMILY"
                return@withContext FamilyMemberPolicy(
                    max_stream_size_mb = maxMb,
                    can_upload = canUpload,
                    allowed_folder = folder
                )
            }
        } catch (_: Throwable) {
            // fallback
        } finally {
            conn?.disconnect()
        }
        null
    }

    internal fun encodeTelegramLinkMarker(telegramUserId: Long, telegramUsername: String?): String {
        val cleanTgUser = telegramUsername?.trim()?.removePrefix("@").orEmpty()
        return "tg:$telegramUserId:$cleanTgUser"
    }

    internal fun decodeTelegramLinkMarker(ipAddress: String?): Pair<Long, String?> {
        val raw = ipAddress?.trim().orEmpty()
        if (!raw.startsWith("tg:")) return 0L to null
        val parts = raw.split(":", limit = 3)
        val uid = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
        val uname = parts.getOrNull(2)?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
        return uid to uname
    }

    internal fun classifyPatchResponse(code: Int, body: String): PatchOutcome = when {
        code in 200..299 -> {
            val trimmed = body.trim()
            if (trimmed.startsWith("[") && trimmed != "[]") {
                PatchOutcome.Updated
            } else {
                PatchOutcome.RejectedOrNotFound
            }
        }
        code == 400 && (
            body.contains("telegram_user_id", ignoreCase = true) ||
                body.contains("telegram_linked_at", ignoreCase = true)
            ) -> PatchOutcome.MissingColumn
        else -> PatchOutcome.Failed
    }

    private fun patchOutcome(endpoint: String, payload: String): PatchOutcome = try {
        val (code, body) = executeHttpPatch(
            url = "$BASE_URL$endpoint",
            headers = patchHeaders(preferRepresentation = true),
            body = payload
        )
        classifyPatchResponse(code, body)
    } catch (_: Throwable) {
        PatchOutcome.Failed
    }

    /**
     * Link a Telegram user ID (and optional Telegram username) to an existing Kunjo user.
     * Falls back to storing a `tg:<id>:<username>` marker in `ip_address` only when the dedicated
     * `telegram_user_id` column is not present on the live table.
     */
    suspend fun linkTelegramUserId(
        kunjoUsername: String,
        telegramUserId: Long,
        telegramUsername: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext false
        linkTelegramUserIdWith(
            kunjoUsername = kunjoUsername,
            telegramUserId = telegramUserId,
            telegramUsername = telegramUsername,
            executePatch = ::patchOutcome
        )
    }

    internal fun linkTelegramUserIdWith(
        kunjoUsername: String,
        telegramUserId: Long,
        telegramUsername: String? = null,
        executePatch: (endpoint: String, payload: String) -> PatchOutcome
    ): Boolean {
        if (telegramUserId <= 0L) return false
        val cleanUser = normalizeUsername(kunjoUsername)
        if (cleanUser.isBlank()) return false
        val encoded = URLEncoder.encode(cleanUser, "UTF-8")
        // Only link unowned rows or rows already linked to this exact Telegram user ID.
        val guardedEndpoint =
            "/kunjo_users?username=eq.$encoded&or=(telegram_user_id.is.null,telegram_user_id.eq.$telegramUserId)"
        val legacyEndpoint =
            "/kunjo_users?username=eq.$encoded&or=(ip_address.is.null,ip_address.not.like.${URLEncoder.encode("tg:*", "UTF-8")},ip_address.like.${URLEncoder.encode("tg:$telegramUserId:*", "UTF-8")})"

        val primaryPayload = json.encodeToString(
            TelegramLinkPatch(
                telegram_user_id = telegramUserId,
                telegram_linked_at = System.currentTimeMillis()
            )
        )
        val ipPayload = json.encodeToString(
            IpAddressTelegramLinkPatch(ip_address = encodeTelegramLinkMarker(telegramUserId, telegramUsername))
        )

        return when (executePatch(guardedEndpoint, primaryPayload)) {
            PatchOutcome.Updated -> {
                if (!telegramUsername.isNullOrBlank()) {
                    executePatch(guardedEndpoint, ipPayload)
                }
                true
            }
            PatchOutcome.MissingColumn -> executePatch(legacyEndpoint, ipPayload) == PatchOutcome.Updated
            PatchOutcome.RejectedOrNotFound,
            PatchOutcome.Failed -> false
        }
    }

    /**
     * Update last_seen_at timestamp for a user.
     */
    suspend fun updateLastSeen(kunjoUsername: String): Boolean = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext false
        val cleanUser = normalizeUsername(kunjoUsername)
        if (cleanUser.isBlank()) return@withContext false
        try {
            val encoded = URLEncoder.encode(cleanUser, "UTF-8")
            val payload = json.encodeToString(LastSeenPatch(last_seen_at = System.currentTimeMillis()))
            val (code, _) = executeHttpPatch(
                url = "$BASE_URL/kunjo_users?username=eq.$encoded",
                headers = patchHeaders(preferRepresentation = false),
                body = payload
            )
            code in 200..299
        } catch (_: Throwable) {
            false
        }
    }
}
