package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// ConfigStore.kt
//
// Wraps DataStore<Preferences> for:
//   • AppConfig (hsbcNewFrom, anniversary dates, offsets,
//                salaryDay, cardDueDays, customCards)
//   • Merchant memory map  { merchantKey → Category }
// ─────────────────────────────────────────────────────────────────────────────

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.pratik.smartexpenses.BuildConfig
import `in`.pratik.smartexpenses.engine.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "app_config")

@Singleton
class ConfigStore @Inject constructor(@ApplicationContext private val ctx: Context) {

    private val store = ctx.dataStore

    private val KEY_HSBC_NEW_FROM       = stringPreferencesKey("hsbc_new_from")
    private val KEY_AIRTEL_ANNIVERSARY  = stringPreferencesKey("airtel_anniversary")
    private val KEY_HSBC_ANNIVERSARY    = stringPreferencesKey("hsbc_anniversary")
    private val KEY_AIRTEL_OFFSET       = doublePreferencesKey("airtel_year_offset")
    private val KEY_HSBC_OFFSET         = doublePreferencesKey("hsbc_year_offset")
    private val KEY_SALARY_DAY          = intPreferencesKey("salary_day")
    private val KEY_CARD_DUE_DAYS       = stringPreferencesKey("card_due_days")
    private val KEY_CUSTOM_CARDS        = stringPreferencesKey("custom_cards")
    private val KEY_MEMORY              = stringPreferencesKey("merchant_memory")
    private val KEY_EMAIL_SYNC_URL      = stringPreferencesKey("email_sync_url")
    private val KEY_CARD_NUMBER_ASSIGNMENTS = stringPreferencesKey("card_number_assignments")
    private val KEY_COMPARE_AMOUNT = doublePreferencesKey("compare_last_amount")
    private val KEY_COMPARE_TYPE = stringPreferencesKey("compare_last_type")
    private val KEY_EMAIL_SYNC_TOKEN    = stringPreferencesKey("email_sync_token") // removed during legacy credential cleanup
    private val KEY_EMAIL_AFTER_ROW     = longPreferencesKey("email_after_row")
    private val KEY_EMAIL_DATE_REPAIR   = booleanPreferencesKey("email_date_repair_done")
    private val KEY_EMAIL_ADDON_BACKFILL = booleanPreferencesKey("email_addon_backfill_done")
    private val KEY_LEGACY_DEDUPE_SCAN = booleanPreferencesKey("legacy_dedupe_scan_done")

    val configFlow = store.data.map { p ->
        AppConfig(
            hsbcNewFrom          = p[KEY_HSBC_NEW_FROM]?.toLocalDate() ?: HSBC_NEW_FROM,
            airtelAnniversary    = runCatching { p[KEY_AIRTEL_ANNIVERSARY]?.toLocalDate() }.getOrNull(),
            hsbcAnniversary      = runCatching { p[KEY_HSBC_ANNIVERSARY]?.toLocalDate() }.getOrNull(),
            airtelYearOffset     = p[KEY_AIRTEL_OFFSET] ?: 0.0,
            hsbcYearOffset       = p[KEY_HSBC_OFFSET]  ?: 0.0,
            salaryDay            = (p[KEY_SALARY_DAY] ?: 5).coerceIn(1, 28),
            cardDueDays          = decodeDueDays(p[KEY_CARD_DUE_DAYS]),
            customCards          = decodeCustomCards(p[KEY_CUSTOM_CARDS]),
            emailSyncUrl         = p[KEY_EMAIL_SYNC_URL] ?: BuildConfig.APPS_SCRIPT_URL,
            cardNumberAssignments = decodeCardAssignments(p[KEY_CARD_NUMBER_ASSIGNMENTS]),
            compareLastAmount = p[KEY_COMPARE_AMOUNT] ?: 1000.0,
            compareLastType = runCatching { PayType.valueOf(p[KEY_COMPARE_TYPE] ?: PayType.DINING.name) }.getOrDefault(PayType.DINING),
        )
    }

    suspend fun config(): AppConfig = configFlow.first()

    suspend fun exportPreferencesForBackup(): JSONObject {
        val result = JSONObject()
        store.data.first().asMap().forEach { (key, value) ->
            val type = when (value) {
                is String -> "string"
                is Boolean -> "boolean"
                is Int -> "int"
                is Long -> "long"
                is Double -> "double"
                is Float -> "float"
                else -> return@forEach
            }
            result.put(key.name, JSONObject().put("type", type).put("value", value))
        }
        return result
    }

    suspend fun restorePreferencesFromBackup(values: JSONObject) {
        store.edit { prefs ->
            prefs.clear()
            val keys = values.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val entry = values.optJSONObject(name) ?: continue
                when (entry.optString("type")) {
                    "string" -> prefs[stringPreferencesKey(name)] = entry.optString("value")
                    "boolean" -> prefs[booleanPreferencesKey(name)] = entry.optBoolean("value")
                    "int" -> prefs[intPreferencesKey(name)] = entry.optInt("value")
                    "long" -> prefs[longPreferencesKey(name)] = entry.optLong("value")
                    "double" -> prefs[doublePreferencesKey(name)] = entry.optDouble("value")
                    "float" -> prefs[floatPreferencesKey(name)] = entry.optDouble("value").toFloat()
                }
            }
            prefs.remove(KEY_EMAIL_SYNC_TOKEN)
        }
    }

    suspend fun updateConfig(block: suspend (AppConfig) -> AppConfig) {
        val updated = block(config())
        store.edit { p ->
            if (updated.airtelAnniversary != null) p[KEY_AIRTEL_ANNIVERSARY] = updated.airtelAnniversary.toIso()
            else p.remove(KEY_AIRTEL_ANNIVERSARY)
            if (updated.hsbcAnniversary != null) p[KEY_HSBC_ANNIVERSARY] = updated.hsbcAnniversary.toIso()
            else p.remove(KEY_HSBC_ANNIVERSARY)
            p[KEY_AIRTEL_OFFSET] = updated.airtelYearOffset
            p[KEY_HSBC_OFFSET]   = updated.hsbcYearOffset
            p[KEY_SALARY_DAY]    = updated.salaryDay.coerceIn(1, 28)
            p[KEY_CARD_DUE_DAYS] = updated.cardDueDays.entries.joinToString("|") { "${it.key}=${it.value}" }
            p[KEY_CUSTOM_CARDS]  = encodeCustomCards(updated.customCards)
            p[KEY_EMAIL_SYNC_URL] = updated.emailSyncUrl.trim()
            p[KEY_CARD_NUMBER_ASSIGNMENTS] = updated.cardNumberAssignments.entries.joinToString("|") { "${it.key}=${it.value}" }
            p[KEY_COMPARE_AMOUNT] = updated.compareLastAmount.coerceAtLeast(0.0)
            p[KEY_COMPARE_TYPE] = updated.compareLastType.name
            p.remove(KEY_EMAIL_SYNC_TOKEN)
        }
    }

    suspend fun clearLegacyEmailToken() {
        store.edit { it.remove(KEY_EMAIL_SYNC_TOKEN) }
    }

    // ── Merchant memory ───────────────────────────────────────────────────────

    suspend fun merchantMemory(): Map<String, Category> {
        val raw = store.data.first()[KEY_MEMORY] ?: return emptyMap()
        return raw.split("|").mapNotNull { pair ->
            val parts = pair.split("=")
            if (parts.size == 2) runCatching { parts[0] to Category.valueOf(parts[1]) }.getOrNull() else null
        }.toMap()
    }

    suspend fun setMerchantCategory(key: String, category: Category) {
        store.edit { p ->
            val current = p[KEY_MEMORY] ?: ""
            val map = current.split("|").mapNotNull { pair ->
                val parts = pair.split("="); if (parts.size == 2) parts[0] to parts[1] else null
            }.toMap().toMutableMap()
            map[key] = category.name
            p[KEY_MEMORY] = map.entries.joinToString("|") { "${it.key}=${it.value}" }
        }
    }

    suspend fun emailAfterRow(): Long = store.data.first()[KEY_EMAIL_AFTER_ROW] ?: 0L

    suspend fun setEmailAfterRow(row: Long) {
        store.edit { p -> p[KEY_EMAIL_AFTER_ROW] = row.coerceAtLeast(0L) }
    }

    suspend fun hasRepairedEmailDates(): Boolean = store.data.first()[KEY_EMAIL_DATE_REPAIR] ?: false

    suspend fun markEmailDatesRepaired() {
        store.edit { p -> p[KEY_EMAIL_DATE_REPAIR] = true }
    }

    suspend fun legacyDedupeScanDone(): Boolean = store.data.first()[KEY_LEGACY_DEDUPE_SCAN] ?: false
    suspend fun markLegacyDedupeScanDone() { store.edit { p -> p[KEY_LEGACY_DEDUPE_SCAN] = true } }

    suspend fun emailAfterRowForAddonBackfill(): Long {
        val preferences = store.data.first()
        if (preferences[KEY_EMAIL_ADDON_BACKFILL] == true) return preferences[KEY_EMAIL_AFTER_ROW] ?: 0L
        store.edit { p ->
            p[KEY_EMAIL_AFTER_ROW] = 0L
            p[KEY_EMAIL_ADDON_BACKFILL] = true
        }
        return 0L
    }

    // ── Custom card & due day serialization ───────────────────────────────────

    private fun decodeDueDays(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split("|").mapNotNull { pair ->
            val parts = pair.split("=")
            val day = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size == 2 && day != null && day in 1..28) parts[0] to day else null
        }.toMap()
    }

    private fun decodeCardAssignments(raw: String?): Map<String, String> = raw.orEmpty().split("|").mapNotNull { pair ->
        val parts = pair.split("=", limit = 2)
        if (parts.size == 2 && parts[0].matches(Regex("\\d{4}")) && parts[1].isNotBlank()) parts[0] to parts[1] else null
    }.toMap()

    private fun encodeCustomCards(cards: List<CustomCardDef>): String =
        cards.joinToString("\n") { c ->
            val safeName = c.name.replace("~", " ").replace("\n", " ").trim()
            listOf(
                c.id,
                safeName,
                c.last4,
                c.stmtDay.toString(),
                c.baseRatePct.toString(),
                c.monthlyCap?.toString() ?: "",
                c.feeWaiverSpend?.toString() ?: "",
                c.annualFee.toString(),
                c.anniversary?.toIso() ?: "",
                c.yearOffset.toString(),
                c.perTxCap?.toString() ?: "",
                c.isDebit.toString(),
                c.dueDay?.toString() ?: "",
                c.isRuPay.toString(),
                c.addonLast4s.joinToString(","),
                c.fuelRatePct.toString(),
                c.fuelMonthlyCap?.toString() ?: "",
                c.tanishqRatePct.toString(),
                c.rewardsArePoints.toString(),
                c.rewardPointsLabel,
                c.rateVerified.toString(),
                c.fuelRewardPointsPer100.toString(),
                c.fuelRewardPointValueInr.toString(),
                c.fuelSurchargeRatePct.toString(),
                c.fuelSurchargeWaiverPct.toString(),
                c.fuelSurchargeWaiverCap?.toString() ?: "",
                c.fuelSurchargeWaiverMaxTransaction?.toString() ?: "",
                c.fuelSurchargeGstPct.toString(),
                c.emailSyncPrimary.toString(),
            ).joinToString("~")
        }

    private fun decodeCustomCards(raw: String?): List<CustomCardDef> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val f = line.split("~")
            if (f.size < 10) return@mapNotNull null
            runCatching {
                val isSbiBpcl = f[0] == "CUSTOM_6592"
                val hasFuelPointConfig = !f.getOrNull(21).isNullOrBlank()
                CustomCardDef(
                    id             = f[0],
                    name           = if (f[0] == "CUSTOM_4250" && f[1].equals("HDFC Tata Neu", ignoreCase = true)) "HDFC Tata Neu Plus" else f[1],
                    last4          = f[2],
                    stmtDay        = f[3].toIntOrNull() ?: 15,
                    baseRatePct    = f[4].toDoubleOrNull()?.let {
                        when {
                            isSbiBpcl && !hasFuelPointConfig -> (f.getOrNull(4)?.toDoubleOrNull() ?: 0.25) * 4.0
                            f[0] == "CUSTOM_4250" && f[1].contains("TATA NEU", ignoreCase = true) && it == 0.0 -> 1.0
                            else -> it
                        }
                    } ?: 1.0,
                    monthlyCap     = f[5].toDoubleOrNull(),
                    feeWaiverSpend = f[6].toIntOrNull(),
                    annualFee      = f[7].toIntOrNull() ?: 0,
                    anniversary    = f[8].takeIf { it.isNotBlank() }?.toLocalDate(),
                    yearOffset     = f[9].toDoubleOrNull() ?: 0.0,
                    perTxCap       = f.getOrNull(10)?.toDoubleOrNull(),
                    isDebit        = f.getOrNull(11)?.toBooleanStrictOrNull() ?: false,
                    dueDay         = f.getOrNull(12)?.toIntOrNull(),
                    isRuPay        = f.getOrNull(13)?.toBooleanStrictOrNull() ?: false,
                    addonLast4s    = f.getOrNull(14)?.split(",")?.map { it.trim() }?.filter { it.length == 4 } ?: emptyList(),
                    fuelRatePct    = f.getOrNull(15)?.toDoubleOrNull()
                        ?: if (f[0] == "CUSTOM_6592") 6.25 else 0.0,
                    fuelMonthlyCap = f.getOrNull(16)?.toDoubleOrNull()
                        ?: if (f[0] == "CUSTOM_6592") 625.0 else null,
                    fuelRewardPointsPer100 = f.getOrNull(21)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 25.0 else 0.0,
                    fuelRewardPointValueInr = f.getOrNull(22)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 0.25 else 0.0,
                    fuelSurchargeRatePct = f.getOrNull(23)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 1.0 else 0.0,
                    fuelSurchargeWaiverPct = f.getOrNull(24)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 100.0 else 0.0,
                    fuelSurchargeWaiverCap = f.getOrNull(25)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 100.0 else null,
                    fuelSurchargeWaiverMaxTransaction = f.getOrNull(26)?.toDoubleOrNull()
                        ?: if (isSbiBpcl) 4000.0 else null,
                    fuelSurchargeGstPct = f.getOrNull(27)?.toDoubleOrNull() ?: 18.0,
                    emailSyncPrimary = f.getOrNull(28)?.toBooleanStrictOrNull()
                        ?: f[1].contains("Kotak 811", ignoreCase = true),
                    tanishqRatePct = when {
                        f[0] == "CUSTOM_4250" && f[1].contains("TATA NEU", ignoreCase = true) && !f[1].contains("INFINITY", ignoreCase = true) -> 2.0
                        f[1].contains("PLUS", ignoreCase = true) -> 2.0
                        f[1].contains("INFINITY", ignoreCase = true) -> 5.0
                        f.getOrNull(17)?.toDoubleOrNull() != null -> f[17].toDouble()
                        else -> 0.0
                    },
                    rewardsArePoints = if (isSbiBpcl && !hasFuelPointConfig) true else {
                        f.getOrNull(18)?.toBooleanStrictOrNull()
                            ?: (isSbiBpcl || f[1].contains("TATA NEU", ignoreCase = true))
                    },
                    rewardPointsLabel = if (isSbiBpcl && !hasFuelPointConfig) "SBI Reward Points" else {
                        f.getOrNull(19)?.takeIf { it.isNotBlank() } ?: when {
                            f[1].contains("TATA NEU", ignoreCase = true) -> "NeuCoins"
                            f[1].contains("PRIVILEGE", ignoreCase = true) -> "EDGE Reward points"
                            isSbiBpcl -> "SBI Reward Points"
                            else -> "Reward points"
                        }
                    },
                    rateVerified = f.getOrNull(20)?.toBooleanStrictOrNull() ?: false,
                )
            }.getOrNull()
        }
    }
}
