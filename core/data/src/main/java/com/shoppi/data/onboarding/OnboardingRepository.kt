package com.shoppi.data.onboarding

import com.shoppi.data.account.AdminDraft
import com.shoppi.data.account.CompanyDraft
import com.shoppi.data.account.CreateAccountFailure
import com.shoppi.data.account.AccountRepository
import com.shoppi.data.account.CreateAccountResult
import com.shoppi.data.clock.Clock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.dao.CompanyDao
import com.shoppi.database.dao.LocalUserDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.model.gst.ShopType
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Onboarding draft persistence and the idempotent finish transaction.
 *
 * Draft storage: the whole draft is one org.json payload under the
 * single app_settings key [DRAFT_KEY] (schema v1 has no draft table).
 * A missing key loads as null; a corrupt payload (unparseable, or a
 * required field missing) also loads as null and its key is deleted so
 * the next save starts clean. Unknown shop-type storage values fall
 * back to [ShopType.MIXED] via [ShopType.fromStorage], mirroring the
 * web recorded-type fallback in src/lib/onboarding-steps.ts
 * (shopTypeToRecord: selected ?? existing ?? "mixed").
 *
 * Completion: [hasCompletedOnboarding] is true when the first live
 * company (see CompanyDao.getFirstLiveCompany) already carries an
 * onboardingCompletedAt stamp.
 *
 * Finish is idempotent, mirroring the web finish in
 * src/lib/onboarding-finish.ts (computeOnboardingPlan): re-running it
 * after a successful finish writes nothing twice and reports the same
 * ids. When onboarding is already completed, finish clears any stale
 * draft and returns the first company's id with its first admin's id,
 * without touching the recorded shop type. Otherwise it delegates to
 * AccountRepository.createCompanyWithAdmin in one transaction, with
 * onboardingCompletedAt stamped from the clock so the company is
 * created already completed; on success the draft is cleared
 * best-effort after that transaction (a failed clear is safe because
 * a retry takes the already-completed path above), and on failure the
 * account failure is mapped through unchanged with the draft kept.
 *
 * Web-parity note: the web finish also enables the selected shop
 * type's presets and always seeds an "uncategorized" category
 * (src/lib/onboarding-finish.ts:126-166). Android performs those writes
 * after a successful create through [seedCompanyDefaults] (wired in
 * AppGraph to CategorySeeder.ensureUncategorized plus
 * CompanyPresetRepository.seedDefaultsInTransaction) so a brand-new
 * company gets Uncategorized and its defaults exactly once; the marker
 * written by that seeding makes a retry a no-op. A seeding failure is
 * best-effort: the next dashboard/catalog/settings entry point retries
 * via CompanyPresetRepository.ensureSeeded because no marker was left.
 *
 * Mapping normalization: a blank gstin is stored as null; every other
 * field, including the state name/code pair, is stored as given (the
 * UI supplies the canonical pair from IndianStates).
 */
class OnboardingRepository(
    private val companyDao: CompanyDao,
    private val localUserDao: LocalUserDao,
    private val appSettingDao: AppSettingDao,
    private val accountRepository: AccountRepository,
    private val clock: Clock,
    /** Database handle for the post-create seeding callback; null disables seeding. */
    private val database: ShoppiDatabase? = null,
    /** Called once after a successful create, never on the completed-onboarding retry path. */
    private val seedCompanyDefaults: suspend (ShoppiDatabase, String) -> Unit = { _, _ -> },
) {

    suspend fun loadDraft(): OnboardingDraft? {
        val raw = appSettingDao.getByKey(DRAFT_KEY)?.value ?: return null
        return try {
            parseDraft(JSONObject(raw))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Corrupt payload: delete the key and report no draft.
            try {
                appSettingDao.deleteByKey(DRAFT_KEY)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            null
        }
    }

    suspend fun saveDraft(draft: OnboardingDraft) {
        appSettingDao.put(
            AppSettingEntity(
                key = DRAFT_KEY,
                value = draftPayload(draft),
                updatedAt = clock.nowMillis(),
            ),
        )
    }

    suspend fun clearDraft() {
        appSettingDao.deleteByKey(DRAFT_KEY)
    }

    suspend fun hasCompletedOnboarding(): Boolean =
        companyDao.getFirstLiveCompany()?.onboardingCompletedAt != null

    suspend fun finish(draft: OnboardingDraft, adminPassword: CharArray): FinishOnboardingResult {
        val existingCompany = companyDao.getFirstLiveCompany()
        if (existingCompany?.onboardingCompletedAt != null) {
            val userId = localUserDao.getFirstAdminUserIdForCompany(existingCompany.id)
                ?: return FinishOnboardingResult.Failure(
                    reason = CreateAccountFailure.STORAGE,
                    message = STORAGE_MESSAGE,
                )
            clearDraftBestEffort()
            return FinishOnboardingResult.Success(
                companyId = existingCompany.id,
                userId = userId,
            )
        }

        val companyDraft = CompanyDraft(
            name = draft.companyName,
            gstin = draft.gstin?.trim()?.takeIf { it.isNotEmpty() },
            phone = draft.phone,
            email = draft.email,
            addressLine1 = draft.addressLine1,
            addressLine2 = draft.addressLine2,
            city = draft.city,
            state = draft.state,
            stateCode = draft.stateCode,
            pincode = draft.pincode,
            invoicePrefix = draft.invoicePrefix,
            shopType = draft.shopType.storageValue,
        )
        val adminDraft = AdminDraft(
            displayName = draft.adminDisplayName,
            username = draft.adminUsername,
            email = draft.adminEmail,
        )

        return when (val result = accountRepository.createCompanyWithAdmin(
            company = companyDraft,
            admin = adminDraft,
            password = adminPassword,
            onboardingCompletedAt = clock.nowMillis(),
        )) {
            is CreateAccountResult.Success -> {
                val companyId = localUserDao.getById(result.userId)?.companyId
                    ?: companyDao.getFirstLiveCompany()?.id
                if (companyId == null) {
                    FinishOnboardingResult.Failure(
                        reason = CreateAccountFailure.STORAGE,
                        message = STORAGE_MESSAGE,
                    )
                } else {
                    // C5: after create commits, seed Uncategorized + the
                    // shop type's defaults exactly once. Best-effort: a
                    // failure leaves no marker, so the next entry point
                    // retries via ensureSeeded; it must not undo a
                    // completed onboarding.
                    seedDefaultsBestEffort(companyId)
                    // Best-effort: the create transaction already committed,
                    // and a retry recovers via the already-completed path.
                    clearDraftBestEffort()
                    FinishOnboardingResult.Success(
                        companyId = companyId,
                        userId = result.userId,
                    )
                }
            }
            is CreateAccountResult.Failure -> FinishOnboardingResult.Failure(
                reason = result.reason,
                message = result.message,
            )
        }
    }

    private suspend fun seedDefaultsBestEffort(companyId: String) {
        val db = database ?: return
        try {
            seedCompanyDefaults(db, companyId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Seeding is a follow-up to a committed create: a failure
            // must not fail onboarding, and because no marker was
            // written the next entry point will retry the seed.
        }
    }

    private suspend fun clearDraftBestEffort() {
        try {
            clearDraft()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Draft cleanup must not fail a completed onboarding.
        }
    }

    private fun parseDraft(json: JSONObject): OnboardingDraft = OnboardingDraft(
        companyName = json.getString("companyName"),
        gstin = json.optNullableString("gstin"),
        phone = json.optNullableString("phone"),
        email = json.optNullableString("email"),
        addressLine1 = json.optNullableString("addressLine1"),
        addressLine2 = json.optNullableString("addressLine2"),
        city = json.optNullableString("city"),
        state = json.optNullableString("state"),
        stateCode = json.optNullableString("stateCode"),
        pincode = json.optNullableString("pincode"),
        invoicePrefix = json.getString("invoicePrefix"),
        shopType = ShopType.fromStorage(json.optNullableString("shopType")),
        adminDisplayName = json.getString("adminDisplayName"),
        adminUsername = json.getString("adminUsername"),
        adminEmail = json.getString("adminEmail"),
    )

    private fun JSONObject.optNullableString(name: String): String? =
        if (!has(name) || isNull(name)) null else getString(name)

    private fun draftPayload(draft: OnboardingDraft): String = JSONObject().apply {
        put("companyName", draft.companyName)
        put("gstin", draft.gstin ?: JSONObject.NULL)
        put("phone", draft.phone ?: JSONObject.NULL)
        put("email", draft.email ?: JSONObject.NULL)
        put("addressLine1", draft.addressLine1 ?: JSONObject.NULL)
        put("addressLine2", draft.addressLine2 ?: JSONObject.NULL)
        put("city", draft.city ?: JSONObject.NULL)
        put("state", draft.state ?: JSONObject.NULL)
        put("stateCode", draft.stateCode ?: JSONObject.NULL)
        put("pincode", draft.pincode ?: JSONObject.NULL)
        put("invoicePrefix", draft.invoicePrefix)
        put("shopType", draft.shopType.storageValue)
        put("adminDisplayName", draft.adminDisplayName)
        put("adminUsername", draft.adminUsername)
        put("adminEmail", draft.adminEmail)
    }.toString()

    private companion object {
        const val DRAFT_KEY = "onboarding_draft_v1"
        const val STORAGE_MESSAGE = "Could not create the account. Please try again."
    }
}
