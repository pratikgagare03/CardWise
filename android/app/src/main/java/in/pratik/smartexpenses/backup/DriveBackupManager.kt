package `in`.pratik.smartexpenses.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.withTransaction
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.pratik.smartexpenses.data.*
import `in`.pratik.smartexpenses.engine.Category
import `in`.pratik.smartexpenses.engine.canonical
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

data class DriveBackupStatus(
    val enabled: Boolean = false,
    val passwordSet: Boolean = false,
    val lastBackupAt: Long = 0L,
    val busy: Boolean = false,
    val message: String = "",
)

/** Encrypted JSON snapshots in a visible Google Drive folder. */
@Singleton
class DriveBackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val configStore: ConfigStore,
    private val repository: TransactionRepository,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<DriveBackupStatus> = _status

    fun saveEncryptionPassword(password: String) {
        require(password.length >= 10) { "Use at least 10 characters for the backup password." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, localKey())
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(1 + cipher.iv.size + encrypted.size)
            .put(cipher.iv.size.toByte()).put(cipher.iv).put(encrypted).array()
        prefs.edit().putString(KEY_WRAPPED_PASSWORD, Base64.getEncoder().encodeToString(packed)).apply()
        refreshStatus("Backup password saved on this phone")
    }

    fun enableDaily() {
        prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        refreshStatus("Daily Drive backup enabled")
    }

    fun disableDaily() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        refreshStatus("Daily Drive backup paused")
    }

    fun setBusy(message: String = "") { _status.value = readStatus().copy(busy = message.isNotBlank(), message = message) }
    fun showMessage(message: String) { _status.value = readStatus().copy(message = message) }

    suspend fun backupNow(passwordOverride: String? = null) = withContext(Dispatchers.IO) {
        setBusy("Creating encrypted backup…")
        try {
            val password = passwordOverride ?: readEncryptionPassword()
                ?: error("Set the backup encryption password first.")
            val token = accessToken()
            val payload = createPayload().toString().toByteArray(Charsets.UTF_8)
            val encrypted = encrypt(payload, password)
            upload(token, encrypted)
            prefs.edit().putLong(KEY_LAST_BACKUP, System.currentTimeMillis()).apply()
            refreshStatus("Drive backup completed")
        } catch (e: Exception) {
            refreshStatus("Backup failed: ${e.message?.take(120) ?: e.javaClass.simpleName}")
            throw e
        }
    }

    suspend fun restoreLatest(passwordOverride: String? = null) = withContext(Dispatchers.IO) {
        setBusy("Downloading latest backup…")
        try {
            val password = passwordOverride ?: readEncryptionPassword()
                ?: error("Enter the backup password used when the backup was created.")
            val encrypted = downloadLatest(accessToken())
            val payload = JSONObject(String(decrypt(encrypted, password), Charsets.UTF_8))
            require(payload.optInt("format") == FORMAT_VERSION) { "This backup format is not supported." }
            val txs = parseTransactions(payload.optJSONArray("transactions") ?: JSONArray())
            val alerts = parseAlerts(payload.optJSONArray("alerts") ?: JSONArray())
            val bills = parseBills(payload.optJSONArray("bills") ?: JSONArray())
            val imports = parseEmailImports(payload.optJSONArray("emailImports") ?: JSONArray())
            val unassigned = parseUnassignedAlerts(payload.optJSONArray("unassignedAlerts") ?: JSONArray())
            val gaps = parseDismissedGaps(payload.optJSONArray("dismissedGaps") ?: JSONArray())
            database.withTransaction {
                val dao = database.transactionDao()
                dao.deleteAllTransactions(); dao.deleteAllAlerts(); dao.deleteAllBills(); dao.deleteAllEmailImports()
                dao.deleteAllUnassignedAlerts(); dao.deleteAllDismissedGaps()
                if (txs.isNotEmpty()) dao.insertTransactionsForBackup(txs)
                if (alerts.isNotEmpty()) dao.insertAlertsForBackup(alerts)
                if (bills.isNotEmpty()) dao.insertBillsForBackup(bills)
                if (imports.isNotEmpty()) dao.insertEmailImportsForBackup(imports)
                if (unassigned.isNotEmpty()) dao.insertUnassignedAlertsForBackup(unassigned)
                if (gaps.isNotEmpty()) dao.insertDismissedGapsForBackup(gaps)
            }
            configStore.restorePreferencesFromBackup(payload.optJSONObject("preferences") ?: JSONObject())
            repository.refreshWidgets()
            refreshStatus("Drive backup restored")
        } catch (e: Exception) {
            refreshStatus("Restore failed: ${e.message?.take(120) ?: e.javaClass.simpleName}")
            throw e
        }
    }

    suspend fun runScheduledBackup() {
        if (!prefs.getBoolean(KEY_ENABLED, false)) return
        backupNow()
    }

    private suspend fun createPayload(): JSONObject {
        val dao = database.transactionDao()
        return JSONObject()
            .put("format", FORMAT_VERSION)
            .put("createdAt", System.currentTimeMillis())
            .put("transactions", JSONArray().also { a -> dao.all().forEach { a.put(it.toJson()) } })
            .put("alerts", JSONArray().also { a -> dao.allAlertsForBackup().forEach { a.put(it.toJson()) } })
            .put("bills", JSONArray().also { a -> dao.allBillsForBackup().forEach { a.put(it.toJson()) } })
            .put("emailImports", JSONArray().also { a -> dao.allEmailImportsForBackup().forEach { a.put(it.toJson()) } })
            .put("unassignedAlerts", JSONArray().also { a -> dao.allUnassignedAlertsForBackup().forEach { a.put(it.toJson()) } })
            .put("dismissedGaps", JSONArray().also { a -> dao.allDismissedGaps().forEach { a.put(JSONObject().put("key", it.key)) } })
            .put("preferences", configStore.exportPreferencesForBackup())
    }

    private suspend fun accessToken(): String {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
        val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request))
        check(!result.hasResolution()) { "Reconnect Drive backup in Settings to grant access." }
        return result.accessToken?.takeIf { it.isNotBlank() }
            ?: error("Google did not provide a Drive access token. Reconnect Drive backup in Settings.")
    }

    private fun upload(token: String, bytes: ByteArray) {
        val folder = findOrCreateFolder(token)
        val old = findBackupFile(token, folder)
        if (old != null) {
            request("PATCH", "https://www.googleapis.com/upload/drive/v3/files/${old.optString("id")}?uploadType=media", token, bytes, "application/octet-stream")
            return
        }
        val boundary = "se_${System.currentTimeMillis()}"
        val metadata = JSONObject().put("name", BACKUP_FILE).put("mimeType", "application/octet-stream").put("parents", JSONArray().put(folder))
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${metadata}\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray()
        val suffix = "\r\n--$boundary--".toByteArray()
        request("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id", token, prefix + bytes + suffix, "multipart/related; boundary=$boundary")
    }

    private fun downloadLatest(token: String): ByteArray {
        val folder = findOrCreateFolder(token)
        val file = findBackupFile(token, folder) ?: error("No Smart Expenses backup was found in Drive.")
        return request("GET", "https://www.googleapis.com/drive/v3/files/${file.optString("id")}?alt=media", token)
    }

    private fun findOrCreateFolder(token: String): String {
        val q = "name='$FOLDER_NAME' and mimeType='application/vnd.google-apps.folder' and trashed=false"
        val found = driveJson("GET", "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&spaces=drive&fields=files(id,name)&pageSize=10", token)
            .optJSONArray("files")?.optJSONObject(0)?.optString("id")
        if (!found.isNullOrBlank()) return found
        val body = JSONObject().put("name", FOLDER_NAME).put("mimeType", "application/vnd.google-apps.folder")
        return driveJson("POST", "https://www.googleapis.com/drive/v3/files?fields=id", token, body.toString().toByteArray(), "application/json")
            .optString("id").takeIf { it.isNotBlank() } ?: error("Google Drive did not create the backup folder.")
    }

    private fun findBackupFile(token: String, folder: String): JSONObject? {
        val q = "name='$BACKUP_FILE' and '$folder' in parents and trashed=false"
        return driveJson("GET", "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&spaces=drive&fields=files(id,name,modifiedTime)&pageSize=10", token)
            .optJSONArray("files")?.optJSONObject(0)
    }

    private fun driveJson(method: String, url: String, token: String, body: ByteArray? = null, contentType: String = "application/json"): JSONObject =
        JSONObject(String(request(method, url, token, body, contentType), Charsets.UTF_8))

    private fun request(method: String, url: String, token: String, body: ByteArray? = null, contentType: String = "application/octet-stream"): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 25_000; connection.readTimeout = 45_000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val result = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                val googleMessage = runCatching { JSONObject(String(result)).optJSONObject("error")?.optString("message") }.getOrNull()
                error("Drive request failed ($code)${googleMessage?.let { ": ${it.take(100)}" } ?: ""}")
            }
            return result
        } finally { connection.disconnect() }
    }

    private fun encrypt(clear: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val encrypted = cipher.doFinal(clear)
        return MAGIC + salt + nonce + encrypted
    }

    private fun decrypt(blob: ByteArray, password: String): ByteArray {
        require(blob.size > MAGIC.size + 28 && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "This is not a Smart Expenses backup." }
        val saltStart = MAGIC.size; val nonceStart = saltStart + 16; val cipherStart = nonceStart + 12
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, blob.copyOfRange(saltStart, nonceStart)), GCMParameterSpec(128, blob.copyOfRange(nonceStart, cipherStart)))
        return try { cipher.doFinal(blob.copyOfRange(cipherStart, blob.size)) } catch (_: Exception) { error("Backup password is incorrect or the backup file is damaged.") }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ROUNDS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return javax.crypto.spec.SecretKeySpec(raw, "AES")
    }

    private fun localKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(LOCAL_KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(LOCAL_KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun readEncryptionPassword(): String? = runCatching {
        val encoded = prefs.getString(KEY_WRAPPED_PASSWORD, null) ?: return null
        val packed = Base64.getDecoder().decode(encoded)
        val ivLength = packed[0].toInt() and 0xff
        val iv = packed.copyOfRange(1, 1 + ivLength)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, localKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(packed.copyOfRange(1 + ivLength, packed.size)), Charsets.UTF_8)
    }.getOrNull()

    private fun readStatus() = DriveBackupStatus(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        passwordSet = readEncryptionPassword() != null,
        lastBackupAt = prefs.getLong(KEY_LAST_BACKUP, 0L),
    )

    private fun refreshStatus(message: String) { _status.value = readStatus().copy(message = message) }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun TransactionEntity.toJson() = JSONObject().put("id", id).put("card", card).put("amount", amount).put("date", date).put("time", time).put("merchant", merchant).put("category", category).put("channel", channel).put("guessed", guessed).put("addedAt", addedAt).put("reviewStatus", reviewStatus).put("avl", avl ?: JSONObject.NULL).put("outstanding", outstanding ?: JSONObject.NULL).put("holder", holder ?: JSONObject.NULL).put("sources", sources).put("status", status).put("heldMatchId", heldMatchId ?: JSONObject.NULL).put("arrivedAt", arrivedAt ?: JSONObject.NULL).put("recheckCategory", recheckCategory).put("fuelPaymentMode", fuelPaymentMode)
    private fun AlertEntity.toJson() = JSONObject().put("id", id).put("card", card).put("type", type).put("amount", amount).put("date", date).put("time", time).put("merchant", merchant).put("matchedTxId", matchedTxId ?: JSONObject.NULL).put("details", details).put("status", status).put("createdAt", createdAt)
    private fun CardBillEntity.toJson() = JSONObject().put("cardKey", cardKey).put("amountDue", amountDue).put("dueDate", dueDate).put("billDate", billDate).put("paidAmount", paidAmount).put("appliedPayments", appliedPayments)
    private fun EmailImportEntity.toJson() = JSONObject().put("messageId", messageId).put("importedAt", importedAt)
    private fun UnassignedAlertEntity.toJson() = JSONObject().put("messageId", messageId).put("last4", last4).put("amount", amount).put("date", date).put("merchant", merchant).put("avl", avl ?: JSONObject.NULL).put("arrivedAt", arrivedAt ?: JSONObject.NULL).put("bank", bank)

    private fun parseTransactions(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { row ->
        val rawCategory = row.getString("category")
        val merchant = row.optString("merchant")
        val category = when {
            merchant.contains("TANISHQ", ignoreCase = true) -> Category.TANISHQ.name
            else -> runCatching { Category.valueOf(rawCategory).canonical().name }.getOrDefault(rawCategory)
        }
        TransactionEntity(row.getString("id"), row.getString("card"), row.getDouble("amount"), row.getString("date"), row.optString("time"), row.optString("merchant"), category, row.getString("channel"), row.optBoolean("guessed"), row.optLong("addedAt"), row.optString("reviewStatus"), row.optDouble("avl").takeIf { !it.isNaN() }, row.optDouble("outstanding").takeIf { !it.isNaN() }, row.optString("holder").takeIf { it.isNotBlank() && it != "null" }, row.optString("sources"), row.optString("status", "ACTIVE"), row.optString("heldMatchId").takeIf { it.isNotBlank() && it != "null" }, row.optString("arrivedAt").takeIf { it.isNotBlank() && it != "null" }, row.optBoolean("recheckCategory"), row.optString("fuelPaymentMode", "UNKNOWN"))
    } }
    private fun parseAlerts(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { AlertEntity(it.getString("id"), it.getString("card"), it.getString("type"), it.getDouble("amount"), it.getString("date"), it.optString("time"), it.optString("merchant"), it.optString("matchedTxId").takeIf { v -> v.isNotBlank() && v != "null" }, it.optString("details"), it.optString("status"), it.optLong("createdAt")) } }
    private fun parseBills(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { CardBillEntity(it.getString("cardKey"), it.getDouble("amountDue"), it.getString("dueDate"), it.getString("billDate"), it.optDouble("paidAmount"), it.optString("appliedPayments")) } }
    private fun parseEmailImports(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { EmailImportEntity(it.getString("messageId"), it.optLong("importedAt")) } }
    private fun parseUnassignedAlerts(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { UnassignedAlertEntity(it.getString("messageId"), it.getString("last4"), it.getDouble("amount"), it.getString("date"), it.optString("merchant"), it.optDouble("avl").takeIf { n -> !n.isNaN() }, it.optString("arrivedAt").takeIf { v -> v.isNotBlank() && v != "null" }, it.optString("bank")) } }
    private fun parseDismissedGaps(a: JSONArray) = (0 until a.length()).map { i -> DismissedGapEntity(a.getJSONObject(i).getString("key")) }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val PREFS = "drive_backup"
        private const val KEY_ENABLED = "weekly_enabled"
        private const val KEY_LAST_BACKUP = "last_backup_at"
        private const val KEY_WRAPPED_PASSWORD = "wrapped_backup_password"
        private const val LOCAL_KEY = "smart_expenses_backup_password"
        private const val FOLDER_NAME = "Smart Expenses Backups"
        private const val BACKUP_FILE = "SmartExpenses-latest.sebackup"
        private const val FORMAT_VERSION = 1
        private const val PBKDF2_ROUNDS = 210_000
        private val MAGIC = "SEBK1".toByteArray(Charsets.US_ASCII)
    }
}
