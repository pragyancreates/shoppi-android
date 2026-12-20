package com.shoppi.data.voucher

import java.security.MessageDigest
import java.util.UUID

/**
 * Deterministic voucher ids (M15 spec Dv2/Dv3): the same seeds the startup
 * backfill uses, so the create and backfill paths can never double-create a
 * voucher. `UUID.nameUUIDFromBytes` keeps the ids valid UUIDs for the future
 * web `vouchers.id` (uuid column) and M23 needs no id remap.
 */
object VoucherIds {

    internal fun voucherIdForSales(invoiceId: String): String =
        nameUuid("shoppi:voucher:sales:$invoiceId")

    internal fun voucherIdForReceipt(receiptId: String): String =
        nameUuid("shoppi:voucher:receipt:$receiptId")

    private fun nameUuid(seed: String): String =
        UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8)).toString()
}

/**
 * Wave #5 Dv9 movement dedupe: deterministic LOCAL ids for RPC-caused stock
 * movements, matching the server triggers' `stock_movements.client_ref`
 * derivation verbatim (`md5('sale:' || invoiceId || ':' || lineId)::uuid` and
 * `md5('receive:' || receiptId || ':' || receiptLineId)::uuid` in applied 00058).
 *
 * IMPORTANT: this is a raw MD5 hex digest formatted as a lowercase dashed UUID;
 * it is NOT `UUID.nameUUIDFromBytes` (which rewrites version/variant bits) and
 * must match PostgreSQL's `md5(text)::uuid` text form byte-for-byte.
 */
object MovementIds {

    fun saleMovementId(invoiceId: String, lineId: String): String =
        md5Uuid("sale:$invoiceId:$lineId")

    fun receiveMovementId(receiptId: String, receiptLineId: String): String =
        md5Uuid("receive:$receiptId:$receiptLineId")

    private fun md5Uuid(seed: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        return buildString(36) {
            append(hex, 0, 8).append('-')
            append(hex, 8, 12).append('-')
            append(hex, 12, 16).append('-')
            append(hex, 16, 20).append('-')
            append(hex, 20, 32)
        }
    }
}
