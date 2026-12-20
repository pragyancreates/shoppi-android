package com.shoppi.data.daybook

import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingState
import com.shoppi.database.dao.VoucherDao
import com.shoppi.database.dao.VoucherListRow
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale

/** Fixed Daybook page size; each load fetches one extra row to resolve nextKey. */
const val DAYBOOK_PAGE_SIZE = 50

/**
 * Daybook register reads (spec Dv6): the single read-derivation
 * point behind the list, CSV, and PDF views (Task 7). All SQL stays
 * in [VoucherDao]; this repository maps the query (range bounds,
 * type chip wire value, escaped search pattern) and maps
 * [VoucherListRow] to the model [DaybookEntry]. Mapping rulings:
 * `dateIso = voucherDate` verbatim (writers store date-only
 * `yyyy-MM-dd`; lexicographic bounds assume it), `particulars =
 * narration` verbatim (no web raw-payload fallbacks), `storedPaymentMode
 * = paymentMode`, source/tallyGuid verbatim, and the joined
 * invoice/receipt backlinks. Dr/Cr stays type-derived via the model
 * derivations and the SQL [com.shoppi.database.dao.VoucherAgg].
 */
class DaybookRepository(private val voucherDao: VoucherDao) {

    /**
     * Offset paging over the filtered register, newest first
     * (`voucher_date DESC, id DESC` in SQL). Each load fetches
     * [DAYBOOK_PAGE_SIZE] + 1 rows: an extra row proves a next page
     * exists, so `nextKey = offset + PAGE_SIZE` iff it is present and
     * `prevKey = offset - PAGE_SIZE` iff offset > 0. A reversed range
     * yields an empty page without touching the DAO. Storage
     * exceptions surface as [LoadResult.Error]
     * (ReceiptListPagingSource precedent).
     */
    fun pagingSource(
        companyId: String,
        query: DaybookQuery,
    ): PagingSource<Int, DaybookEntry> = DaybookPagingSource(
        voucherDao = voucherDao,
        companyId = companyId,
        fromDate = query.fromIso?.takeIf { it.isNotEmpty() },
        toDate = query.toIso?.takeIf { it.isNotEmpty() },
        voucherType = query.type.wireValue,
        pattern = searchPattern(query.trimmedSearch),
        isReversedRange = query.isReversedRange,
    )

    /**
     * Live header: filtered Dr/Cr totals (type + search applied)
     * combined with the range-only record count (type/search
     * deliberately ignored), deduplicated so unchanged pairs do not
     * re-emit.
     */
    fun observeHeader(companyId: String, query: DaybookQuery): Flow<DaybookHeader> {
        val fromDate = query.fromIso?.takeIf { it.isNotEmpty() }
        val toDate = query.toIso?.takeIf { it.isNotEmpty() }
        val pattern = searchPattern(query.trimmedSearch)
        return combine(
            voucherDao.observeTotals(
                companyId,
                fromDate,
                toDate,
                query.type.wireValue,
                pattern,
            ),
            voucherDao.observeCountInRange(
                companyId,
                fromDate,
                toDate,
            ),
        ) { totals, rangeCount ->
            DaybookHeader(
                debitPaise = totals.debitPaise,
                creditPaise = totals.creditPaise,
                filteredCount = totals.voucherCount,
                rangeCount = rangeCount,
            )
        }.distinctUntilChanged()
    }

    /**
     * Every filtered row for CSV/PDF export, same order as the list.
     * A reversed range yields an empty list without touching the DAO.
     */
    suspend fun allFiltered(companyId: String, query: DaybookQuery): List<DaybookEntry> {
        if (query.isReversedRange) return emptyList()
        return voucherDao.listAllFiltered(
            companyId,
            query.fromIso?.takeIf { it.isNotEmpty() },
            query.toIso?.takeIf { it.isNotEmpty() },
            query.type.wireValue,
            searchPattern(query.trimmedSearch),
        ).map { it.toEntry() }
    }

    /** Web search query -> escaped LIKE pattern, or null when blank (InvoiceRepository.searchPattern). */
    private fun searchPattern(query: String): String? {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "%$escaped%"
    }
}

/** Row mapping (controller rulings): verbatim fields plus joined backlinks. */
private fun VoucherListRow.toEntry(): DaybookEntry = DaybookEntry(
    id = id,
    companyId = companyId,
    dateIso = voucherDate,
    voucherType = voucherType,
    voucherNumber = voucherNumber,
    partyName = partyName,
    particulars = narration,
    totalAmountPaise = totalAmountPaise,
    storedPaymentMode = paymentMode,
    source = source,
    tallyGuid = tallyGuid,
    invoiceId = invoiceId,
    receiptId = receiptId,
)

/**
 * Offset paging source: keys are row offsets into the filtered,
 * date/id-ordered result. The page size is fixed at
 * [DAYBOOK_PAGE_SIZE] (params.loadSize is intentionally not
 * consulted): each load fetches PAGE_SIZE + 1 rows so the extra row
 * resolves nextKey.
 */
private class DaybookPagingSource(
    private val voucherDao: VoucherDao,
    private val companyId: String,
    private val fromDate: String?,
    private val toDate: String?,
    private val voucherType: String?,
    private val pattern: String?,
    private val isReversedRange: Boolean,
) : PagingSource<Int, DaybookEntry>() {

    override suspend fun load(
        params: LoadParams<Int>,
    ): LoadResult<Int, DaybookEntry> {
        if (isReversedRange) {
            return LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
        }
        return try {
            val offset = (params.key ?: 0).coerceAtLeast(0)
            val rows = voucherDao.listPage(
                companyId,
                fromDate,
                toDate,
                voucherType,
                pattern,
                DAYBOOK_PAGE_SIZE + 1,
                offset,
            )
            val hasNextPage = rows.size > DAYBOOK_PAGE_SIZE
            LoadResult.Page(
                data = rows.take(DAYBOOK_PAGE_SIZE).map { it.toEntry() },
                prevKey = if (offset > 0) offset - DAYBOOK_PAGE_SIZE else null,
                nextKey = if (hasNextPage) offset + DAYBOOK_PAGE_SIZE else null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, DaybookEntry>): Int? =
        state.anchorPosition
}
