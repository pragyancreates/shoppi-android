package com.shoppi.data.user

import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role

class PermissionDeniedException(
    val role: Role,
    val permission: Permission,
) : RuntimeException("Role $role is not permitted to perform $permission")

object RolePermissions {

    private val adminPermissions: Set<Permission> = setOf(
        Permission.MANAGE_SETTINGS,
        Permission.MANAGE_USERS,
        Permission.EDIT_OPENING_DEBT,
        Permission.REVERSE_RECEIPT,
        Permission.DELETE_INVOICE,
        Permission.MANAGE_PRESETS,
        Permission.BACKUP_RESTORE,
        Permission.BILLING,
        Permission.CUSTOMERS,
        Permission.DAYBOOK,
        Permission.LEDGERS,
        Permission.CATALOG,
        Permission.SUPPLIERS,
        Permission.PURCHASE_ORDERS,
        Permission.CREATE_ITEM,
        Permission.EDIT_ITEM,
        Permission.DELETE_SUPPLIER,
        Permission.VIEW_ANALYTICS,
    )

    private val inventorPermissions: Set<Permission> = setOf(
        Permission.BILLING,
        Permission.CUSTOMERS,
        Permission.DAYBOOK,
        Permission.LEDGERS,
        Permission.CATALOG,
        Permission.SUPPLIERS,
        Permission.PURCHASE_ORDERS,
        Permission.CREATE_ITEM,
        Permission.EDIT_ITEM,
        Permission.VIEW_ANALYTICS,
    )

    fun allows(role: Role, permission: Permission): Boolean = when (role) {
        Role.ADMIN -> permission in adminPermissions
        Role.INVENTOR -> permission in inventorPermissions
    }

    fun require(role: Role, permission: Permission) {
        if (!allows(role, permission)) {
            throw PermissionDeniedException(role, permission)
        }
    }
}
