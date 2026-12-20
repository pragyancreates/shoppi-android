package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import java.time.Instant

/**
 * M22 Task 3: pure master-data mapping goldens against synthetic cloud DTOs.
 * Covers spec §6.6 master rows + C1 (onboarding stamp), C3 (category drops),
 * C5 (email placeholder + duplicate abort), and the no-PII failure surface.
 * No real store data, emails or identifiers appear here.
 */
class CloudImportMapperMasterTest {

    private val now = 1_800_000_000_000L
    private val signingId = "user-signing"

    private fun company(
        gstin: String? = null,
        onboardingCompletedAt: String? = "2026-12-01T09:00:00Z",
        address: String? = "1 Synthetic St",
        bankBranchIfsc: String? = "SYNB0000001",
        status: String? = null,
    ) = CloudCompanyDto(
        id = "company-1",
        name = "Synthetic Store",
        status = status,
        gstin = gstin,
        address = address,
        invoicePrefix = "INV",
        onboardingCompletedAt = onboardingCompletedAt,
        createdAt = "2026-12-01T08:00:00Z",
        updatedAt = "2026-12-02T08:00:00Z",
        bankBranchIfsc = bankBranchIfsc,
    )

    private fun signingProfile(email: String? = "signer@example.invalid") = CloudProfileDto(
        id = signingId,
        companyId = "company-1",
        username = "owner",
        email = email,
        fullName = "Owner Name",
        role = "admin",
        createdAt = "2026-12-01T08:00:00Z",
    )

    private fun otherProfile(
        id: String = "user-2",
        username: String = "clerk",
        email: String? = "clerk@example.invalid",
    ) = CloudProfileDto(
        id = id,
        companyId = "company-1",
        username = username,
        email = email,
        fullName = "Clerk Name",
        role = "inventor",
    )

    private fun download(
        companyDto: CloudCompanyDto = company(),
        profiles: List<CloudProfileDto> = listOf(signingProfile()),
        categories: List<CloudCategoryDto> = emptyList(),
        companyPresets: List<CloudCompanyPresetDto> = emptyList(),
        customPresets: List<CloudCustomPresetDto> = emptyList(),
        parties: List<CloudPartyDto> = emptyList(),
        items: List<CloudItemDto> = emptyList(),
    ) = CloudDownload(
        company = companyDto,
        profiles = profiles,
        categories = categories,
        companyPresets = companyPresets,
        customPresets = customPresets,
        parties = parties,
        items = items,
        counts = CloudCounts(0, 0, 0, 0, 0, 0),
    )

    private fun map(
        bundle: CloudDownload,
        randomHashes: MutableList<String> = mutableListOf("random-1", "random-2"),
    ) = CloudImportMapper.mapMaster(
        download = bundle,
        signingAuthUserId = signingId,
        signingPasswordHash = "signing-hash",
        randomUserPasswordHash = { randomHashes.removeAt(0) },
        nowMillis = now,
    )

    @Test fun `company maps verbatim with cloud id, row version and null gstin`() {
        val mapped = map(download(company(gstin = null)))

        assertThat(mapped.company.id).isEqualTo("company-1")
        assertThat(mapped.company.cloudCompanyId).isEqualTo("company-1")
        assertThat(mapped.company.gstin).isNull()
        assertThat(mapped.company.addressLine1).isEqualTo("1 Synthetic St")
        assertThat(mapped.company.bankIfsc).isEqualTo("SYNB0000001")
        assertThat(mapped.company.bankBranch).isNull()
        assertThat(mapped.company.onboardingCompletedAt)
            .isEqualTo(Instant.parse("2026-12-01T09:00:00Z").toEpochMilli())
        assertThat(mapped.company.createdAt).isEqualTo(Instant.parse("2026-12-01T08:00:00Z").toEpochMilli())
        assertThat(mapped.company.rowVersion).isEqualTo(1L)
        assertThat(mapped.company.deletedAt).isNull()
    }

    @Test fun `C1 null onboarding timestamp is stamped with import time`() {
        val mapped = map(download(company(onboardingCompletedAt = null)))

        assertThat(mapped.company.onboardingCompletedAt).isEqualTo(now)
    }

    @Test fun `signing user gets signing hash and other users get random hashes`() {
        val mapped = map(download(profiles = listOf(signingProfile(), otherProfile())))

        assertThat(mapped.users).hasSize(2)
        assertThat(mapped.users[0].passwordHash).isEqualTo("signing-hash")
        assertThat(mapped.users[0].cloudUserId).isEqualTo(signingId)
        assertThat(mapped.users[0].role).isEqualTo("admin")
        assertThat(mapped.users[1].passwordHash).isEqualTo("random-1")
        assertThat(mapped.users[1].isActive).isTrue()
        assertThat(mapped.users[1].passwordSalt).isEmpty()
        assertThat(mapped.users[1].passwordParams).isEmpty()
        assertThat(mapped.users[0].createdAt).isEqualTo(Instant.parse("2026-12-01T08:00:00Z").toEpochMilli())
    }

    @Test fun `C5 null emails become deterministic placeholders and are counted`() {
        val mapped = map(
            download(
                profiles = listOf(
                    signingProfile(email = null),
                    otherProfile(id = "user-2", username = "clerk", email = null),
                ),
            ),
        )

        assertThat(mapped.users.map { it.email })
            .containsExactly("owner@imported.local", "clerk@imported.local").inOrder()
        assertThat(mapped.report.placeholderEmails).isEqualTo(2)
    }

    @Test fun `duplicate email after mapping aborts with entity level exception`() {
        val bundle = download(profiles = listOf(signingProfile(), otherProfile(email = "SIGNER@EXAMPLE.INVALID")))

        val failure = runCatching { map(bundle) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ImportMappingException::class.java)
        assertThat((failure as ImportMappingException).entityKind).isEqualTo("user_profiles")
        assertThat(failure.cloudId).isEqualTo("user-2")
        assertThat(failure.message).doesNotContain("SIGNER@EXAMPLE.INVALID")
    }

    @Test fun `C3 dropped category fields are counted and flat category is mapped`() {
        val plain = CloudCategoryDto(id = "cat-1", companyId = "company-1", name = "Plain", slug = "plain")
        val tree = CloudCategoryDto(
            id = "cat-2",
            companyId = "company-1",
            name = "Tree",
            slug = "tree",
            parentId = "cat-1",
            aliases = listOf("alias-a"),
            sortOrder = 7,
            isActive = false,
        )

        val mapped = map(download(categories = listOf(plain, tree)))

        assertThat(mapped.categories.map { it.id }).containsExactly("cat-1", "cat-2").inOrder()
        assertThat(mapped.categories[0].slug).isEqualTo("plain")
        assertThat(mapped.report.droppedCategoryFieldRows).isEqualTo(1)
        assertThat(mapped.categories[0].rowVersion).isEqualTo(1L)
    }

    @Test fun `company presets and archived custom presets map verbatim`() {
        val mapped = map(
            download(
                categories = listOf(CloudCategoryDto(id = "cat-1", name = "Kit category", slug = "kit")),
                companyPresets = listOf(
                    CloudCompanyPresetDto(companyId = "company-1", presetKey = "mobiles", source = "system"),
                ),
                customPresets = listOf(
                    CloudCustomPresetDto(
                        id = "custom-1",
                        companyId = "company-1",
                        key = "custom_kit",
                        label = "Kit",
                        fields = kotlinx.serialization.json.buildJsonArray { },
                        defaultGst = "12.00",
                        categoryId = "cat-1",
                        isActive = false,
                    ),
                ),
            ),
        )

        assertThat(mapped.companyPresets.single().presetKey).isEqualTo("mobiles")
        assertThat(mapped.companyPresets.single().createdAt).isEqualTo(now)
        assertThat(mapped.customPresets.single().fieldsJson).isEqualTo("[]")
        assertThat(mapped.customPresets.single().defaultGstPercent).isEqualTo(12)
        assertThat(mapped.customPresets.single().isActive).isFalse()
        assertThat(mapped.report.skippedCustomPresetCount).isEqualTo(0)
    }

    @Test fun `I3 custom presets with null or dangling category are skipped and counted`() {
        val mapped = map(
            download(
                categories = listOf(CloudCategoryDto(id = "cat-1", name = "Live", slug = "live")),
                customPresets = listOf(
                    CloudCustomPresetDto(id = "custom-null", key = "custom_null", label = "Null", categoryId = null),
                    CloudCustomPresetDto(
                        id = "custom-dangling", key = "custom_gone", label = "Gone", categoryId = "cat-deleted",
                    ),
                    CloudCustomPresetDto(
                        id = "custom-live", key = "custom_live", label = "Live", categoryId = "cat-1",
                    ),
                ),
            ),
        )

        assertThat(mapped.customPresets.map { it.id }).containsExactly("custom-live")
        assertThat(mapped.report.skippedCustomPresetCount).isEqualTo(2)
    }

    @Test fun `I3 items with null category still abort fail closed`() {
        val bad = CloudItemDto(
            id = "item-no-category",
            companyId = "company-1",
            sku = "SKU-NOCAT",
            name = "No category",
            categoryId = null,
        )

        val failure = runCatching { map(download(items = listOf(bad))) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ImportMappingException::class.java)
        assertThat((failure as ImportMappingException).entityKind).isEqualTo("stock_items")
        assertThat(failure.cloudId).isEqualTo("item-no-category")
    }

    @Test fun `I4 company status is carried for the sync_state flag`() {
        assertThat(map(download(company(status = "suspended"))).companyStatus).isEqualTo("suspended")
        assertThat(map(download(company(status = null))).companyStatus).isEqualTo("active")
    }

    @Test fun `party keys recomputed and non trading parties skipped`() {
        val customer = CloudPartyDto(
            id = "party-1",
            companyId = "company-1",
            name = "  Synthetic  Traders ",
            partyType = "customer",
            parentGroup = "Sundry Debtors",
            phone = "+91 98765 43210",
            nameKey = "wire-key-ignored",
            phoneNormalized = "wire-ignored",
            openingBalance = "999.99",
            minOrderQty = "12.500",
            openingBalanceDate = "2026-12-01",
            gstin = null,
        )
        val mapped = map(
            download(
                parties = listOf(
                    customer,
                    CloudPartyDto(id = "party-bank", companyId = "company-1", name = "Bank", partyType = "bank"),
                    CloudPartyDto(id = "party-cash", companyId = "company-1", name = "Cash", partyType = "cash"),
                    CloudPartyDto(id = "party-tax", companyId = "company-1", name = "Tax", partyType = "tax"),
                ),
            ),
        )

        assertThat(mapped.parties).hasSize(1)
        val party = mapped.parties.single()
        assertThat(party.nameKey).isEqualTo("synthetic  traders")
        assertThat(party.phoneNormalized).isEqualTo("9876543210")
        assertThat(party.openingBalancePaise).isEqualTo(99_999L)
        assertThat(party.minOrderQtyMilli).isEqualTo(12_500L)
        assertThat(party.openingBalanceDate).isEqualTo("2026-12-01")
        assertThat(party.gstin).isNull()
        assertThat(mapped.report.skippedPartyIds)
            .containsExactly("party-bank", "party-cash", "party-tax").inOrder()
    }

    @Test fun `item stock money quantity rates and supplier fk map correctly`() {
        val item = CloudItemDto(
            id = "item-1",
            companyId = "company-1",
            sku = "SKU-1",
            name = "Synthetic Item",
            categoryId = "cat-1",
            hsnSac = "8528",
            gstRate = "18.00",
            currentStock = "12.50",
            reorderPoint = "2.000",
            costPrice = "100.50",
            sellingPrice = "999.99",
            supplierId = "party-supplier",
            attributes = kotlinx.serialization.json.buildJsonObject {
                put("color", kotlinx.serialization.json.JsonPrimitive("red"))
            },
        )
        val supplier = CloudPartyDto(
            id = "party-supplier",
            companyId = "company-1",
            name = "Supplier",
            partyType = "supplier",
            parentGroup = "Sundry Creditors",
        )
        val orphan = item.copy(id = "item-2", sku = "SKU-2", supplierId = "party-missing")

        val mapped = map(download(parties = listOf(supplier), items = listOf(item, orphan)))

        assertThat(mapped.items[0].currentStockMilli).isEqualTo(12_500L)
        assertThat(mapped.items[0].costPricePaise).isEqualTo(10_050L)
        assertThat(mapped.items[0].sellingPricePaise).isEqualTo(99_999L)
        assertThat(mapped.items[0].gstRateBp).isEqualTo(1_800L)
        assertThat(mapped.items[0].reorderPointMilli).isEqualTo(2_000L)
        assertThat(mapped.items[0].supplierId).isEqualTo("party-supplier")
        assertThat(mapped.items[1].supplierId).isNull()
        assertThat(mapped.items[0].attributesJson).isEqualTo("{\"color\":\"red\"}")
        assertThat(mapped.items[0].rowVersion).isEqualTo(1L)
        assertThat(mapped.items[0].deletedAt).isNull()
    }

    // Gate fix: seven legitimately oversold web items must import verbatim.
    @Test fun `negative current stock and reorder point are signed verbatim snapshots`() {
        val items = (1..7).map { n ->
            CloudItemDto(
                id = "item-neg-$n",
                companyId = "company-1",
                sku = "SKU-NEG-$n",
                name = "Oversold $n",
                categoryId = "cat-1",
                currentStock = "-2.500",
                reorderPoint = "-0.250",
            )
        }

        val mapped = map(download(items = items))

        assertThat(mapped.items).hasSize(7)
        assertThat(mapped.items.map { it.currentStockMilli }).containsExactlyElementsIn(List(7) { -2_500L })
        // Ruling: reorder_point is a snapshot with no web CHECK — signed verbatim.
        assertThat(mapped.items.map { it.reorderPointMilli }).containsExactlyElementsIn(List(7) { -250L })
    }

    @Test fun `unparseable money aborts with entity kind and cloud id only`() {
        val bad = CloudItemDto(
            id = "item-bad",
            companyId = "company-1",
            sku = "SKU-BAD",
            name = "Bad",
            categoryId = "cat-1",
            sellingPrice = "not-a-number",
        )

        val failure = runCatching { map(download(items = listOf(bad))) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ImportMappingException::class.java)
        assertThat((failure as ImportMappingException).entityKind).isEqualTo("stock_items")
        assertThat(failure.cloudId).isEqualTo("item-bad")
        assertThat(failure.message).doesNotContain("not-a-number")
    }

    @Test fun `unparseable quantity aborts with entity kind and cloud id only`() {
        val bad = CloudItemDto(
            id = "item-qty-bad",
            companyId = "company-1",
            sku = "SKU-Q",
            name = "Bad Qty",
            categoryId = "cat-1",
            currentStock = "12.1234",
        )

        val failure = runCatching { map(download(items = listOf(bad))) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ImportMappingException::class.java)
        assertThat((failure as ImportMappingException).cloudId).isEqualTo("item-qty-bad")
        assertThat(failure.message).doesNotContain("12.1234")
    }

    @Test fun `DTO decoding ignores unknown columns and keeps numerics as strings`() {
        val json = """
            {
              "id": "item-json",
              "company_id": "company-1",
              "sku": "SKU-JSON",
              "name": "Json Item",
              "category_id": "cat-1",
              "selling_price": "12.500",
              "current_stock": "3.250",
              "attributes": {"size": "large"},
              "live_only_column": "ignored"
            }
        """.trimIndent()
        val element = cloudJson.parseToJsonElement(json) as JsonObject

        val dto = cloudJson.decodeFromJsonElement(CloudItemDto.serializer(), element)
        val mapped = map(download(items = listOf(dto)))

        assertThat(mapped.items.single().sellingPricePaise).isEqualTo(1_250L)
        assertThat(mapped.items.single().currentStockMilli).isEqualTo(3_250L)
        assertThat(mapped.items.single().attributesJson).isEqualTo("{\"size\":\"large\"}")
    }

    // Gate fix PRIMARY (regression): server row_version is adopted at import;
    // absent values keep the legacy/local default of 1. Financial tables have
    // no server row_version column and stay at 1 (separate suite covers them).
    @Test fun `gate fix master row version adopts DTO value or defaults to one`() {
        fun bundle(version: Long?) = download(
            companyDto = company().copy(rowVersion = version),
            profiles = listOf(signingProfile().copy(rowVersion = version)),
            categories = listOf(
                CloudCategoryDto(id = "cat-1", companyId = "company-1", rowVersion = version, name = "Cat"),
            ),
            customPresets = listOf(
                CloudCustomPresetDto(
                    id = "cp-1", companyId = "company-1", rowVersion = version,
                    key = "cp", label = "CP", categoryId = "cat-1",
                ),
            ),
            parties = listOf(
                CloudPartyDto(
                    id = "party-1", companyId = "company-1", rowVersion = version,
                    name = "Customer", partyType = "customer",
                ),
            ),
            items = listOf(
                CloudItemDto(
                    id = "item-1", companyId = "company-1", rowVersion = version,
                    sku = "SKU-RV", name = "Item", categoryId = "cat-1",
                ),
            ),
        )

        val adopted = map(bundle(7L))
        assertThat(adopted.company.rowVersion).isEqualTo(7L)
        assertThat(adopted.users.single().rowVersion).isEqualTo(7L)
        assertThat(adopted.categories.single().rowVersion).isEqualTo(7L)
        assertThat(adopted.customPresets.single().rowVersion).isEqualTo(7L)
        assertThat(adopted.parties.single().rowVersion).isEqualTo(7L)
        assertThat(adopted.items.single().rowVersion).isEqualTo(7L)

        val fallback = map(bundle(null))
        assertThat(fallback.company.rowVersion).isEqualTo(1L)
        assertThat(fallback.users.single().rowVersion).isEqualTo(1L)
        assertThat(fallback.categories.single().rowVersion).isEqualTo(1L)
        assertThat(fallback.customPresets.single().rowVersion).isEqualTo(1L)
        assertThat(fallback.parties.single().rowVersion).isEqualTo(1L)
        assertThat(fallback.items.single().rowVersion).isEqualTo(1L)
    }
}
