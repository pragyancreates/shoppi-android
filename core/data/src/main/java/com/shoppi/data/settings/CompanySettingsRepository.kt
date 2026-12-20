package com.shoppi.data.settings

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.dao.CompanyDao
import com.shoppi.database.entity.CompanyEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.Locale

/**
 * Transactional save of the shop-owner (company identity + bank) details
 * for one live company.
 *
 * Validation runs first, purely (CompanyDetailsValidation, mirroring web
 * validateCompanyDetails); a validation failure returns field errors and
 * writes nothing. A valid save loads the live row, applies the web
 * normalization from saveCompanyDetails / saveCompanyBankDetails
 * (src/lib/company-settings.ts), bumps updatedAt/rowVersion, updates the
 * row, and enqueues exactly one company outbox row (payload shape mirrors
 * AccountRepository.companyPayload) — all in one transaction. A missing
 * or soft-deleted company (CompanyDao.getById excludes tombstones) is a
 * NOT_FOUND failure result, never a crash and never an insert.
 *
 * Normalization (web company-settings.ts:52-71, 88-93): every text field
 * is trimmed; blank becomes null via textOrNull for address, addressLine2,
 * city, pincode, phone, email, and the bank fields. GSTIN is trimmed,
 * uppercased, blank to null. state/stateCode blank keep the stored value
 * (web omits them from the patch). A null invoicePrefix keeps the stored
 * value; a non-null one goes through normalizeInvoicePrefix (blank to
 * "INV"). Failure messages are fixed strings and carry no input data.
 */
class CompanySettingsRepository(
    private val transactionRunner: TransactionRunner,
    private val companyDao: CompanyDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
) {

    fun observeCompany(companyId: String): Flow<CompanyEntity?> =
        companyDao.observeById(companyId)

    suspend fun saveShopOwner(companyId: String, input: ShopOwnerInput): SettingsResult {
        val validation = CompanyDetailsValidation.validate(input)
        if (!validation.ok) {
            return SettingsResult.Failure(
                reason = SettingsFailure.VALIDATION,
                message = validation.errors.values.firstOrNull() ?: "Store details are not valid.",
                fieldErrors = validation.errors,
            )
        }

        return try {
            transactionRunner.inTransaction { db ->
                val existing = db.companyDao().getById(companyId)
                    ?: return@inTransaction SettingsResult.Failure(
                        reason = SettingsFailure.NOT_FOUND,
                        message = NOT_FOUND_MESSAGE,
                    )

                val now = clock.nowMillis()
                val updated = existing.copy(
                    name = clean(input.name),
                    gstin = clean(input.gstin).uppercase(Locale.ROOT).ifEmpty { null },
                    phone = textOrNull(input.phone),
                    email = textOrNull(input.email),
                    addressLine1 = textOrNull(input.addressLine1),
                    addressLine2 = textOrNull(input.addressLine2),
                    city = textOrNull(input.city),
                    state = clean(input.state).ifEmpty { existing.state },
                    stateCode = clean(input.stateCode).ifEmpty { existing.stateCode },
                    pincode = textOrNull(input.pincode),
                    invoicePrefix = input.invoicePrefix?.let {
                        CompanyDetailsValidation.normalizeInvoicePrefix(it)
                    } ?: existing.invoicePrefix,
                    bankName = textOrNull(input.bankName),
                    bankAccountHolder = textOrNull(input.bankAccountHolder),
                    bankAccountNumber = textOrNull(input.bankAccountNumber),
                    bankBranch = textOrNull(input.bankBranch),
                    bankIfsc = textOrNull(input.bankIfsc),
                    updatedAt = now,
                    rowVersion = existing.rowVersion + 1,
                )
                db.companyDao().update(updated)
                outboxWriter.record(
                    entityType = ENTITY_TYPE,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = companyPayload(updated),
                    baseRowVersion = existing.rowVersion,
                )
                SettingsResult.Success(updated.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SettingsResult.Failure(
                reason = SettingsFailure.STORAGE,
                message = STORAGE_MESSAGE,
            )
        }
    }

    private fun clean(value: String?): String = value?.trim().orEmpty()

    private fun textOrNull(value: String?): String? = clean(value).ifEmpty { null }

    private fun companyPayload(company: CompanyEntity): String = JSONObject().apply {
        put("id", company.id)
        put("name", company.name)
        put("gstin", company.gstin ?: JSONObject.NULL)
        put("phone", company.phone ?: JSONObject.NULL)
        put("email", company.email ?: JSONObject.NULL)
        put("addressLine1", company.addressLine1 ?: JSONObject.NULL)
        put("addressLine2", company.addressLine2 ?: JSONObject.NULL)
        put("city", company.city ?: JSONObject.NULL)
        put("state", company.state ?: JSONObject.NULL)
        put("stateCode", company.stateCode ?: JSONObject.NULL)
        put("pincode", company.pincode ?: JSONObject.NULL)
        put("invoicePrefix", company.invoicePrefix)
        put("bankName", company.bankName ?: JSONObject.NULL)
        put("bankAccountHolder", company.bankAccountHolder ?: JSONObject.NULL)
        put("bankAccountNumber", company.bankAccountNumber ?: JSONObject.NULL)
        put("bankBranch", company.bankBranch ?: JSONObject.NULL)
        put("bankIfsc", company.bankIfsc ?: JSONObject.NULL)
        put("shopType", company.shopType ?: JSONObject.NULL)
        put("onboardingCompletedAt", company.onboardingCompletedAt ?: JSONObject.NULL)
        put("cloudCompanyId", company.cloudCompanyId ?: JSONObject.NULL)
        put("createdAt", company.createdAt)
        put("updatedAt", company.updatedAt)
        put("rowVersion", company.rowVersion)
        put("deletedAt", company.deletedAt ?: JSONObject.NULL)
    }.toString()

    private companion object {
        const val ENTITY_TYPE = "company"
        const val OP_UPSERT = "UPSERT"
        const val NOT_FOUND_MESSAGE = "Company not found."
        const val STORAGE_MESSAGE = "Could not save store details. Please try again."
    }
}
