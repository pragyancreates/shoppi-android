package com.shoppi.data.user

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import org.junit.Assert.assertThrows
import org.junit.Test

class RolePermissionsTest {

    @Test
    fun `admin allows every permission`() {
        for (permission in Permission.entries) {
            assertThat(RolePermissions.allows(Role.ADMIN, permission)).isTrue()
        }
    }

    @Test
    fun `inventor allows exactly the operational permissions and denies the rest`() {
        val allowed = setOf(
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
        val denied = setOf(
            Permission.MANAGE_SETTINGS,
            Permission.MANAGE_USERS,
            Permission.EDIT_OPENING_DEBT,
            Permission.REVERSE_RECEIPT,
            Permission.DELETE_INVOICE,
            Permission.MANAGE_PRESETS,
            Permission.BACKUP_RESTORE,
            Permission.DELETE_SUPPLIER,
        )
        assertThat(allowed.union(denied)).isEqualTo(Permission.entries.toSet())
        for (permission in Permission.entries) {
            assertThat(RolePermissions.allows(Role.INVENTOR, permission))
                .isEqualTo(permission in allowed)
        }
        for (permission in denied) {
            assertThat(RolePermissions.allows(Role.INVENTOR, permission)).isFalse()
        }
    }

    @Test
    fun `both shipped roles allow VIEW_ANALYTICS`() {
        assertThat(RolePermissions.allows(Role.ADMIN, Permission.VIEW_ANALYTICS)).isTrue()
        assertThat(RolePermissions.allows(Role.INVENTOR, Permission.VIEW_ANALYTICS)).isTrue()
    }

    @Test
    fun `admin allows DELETE_SUPPLIER and inventor denies it`() {
        assertThat(RolePermissions.allows(Role.ADMIN, Permission.DELETE_SUPPLIER)).isTrue()
        assertThat(RolePermissions.allows(Role.INVENTOR, Permission.DELETE_SUPPLIER)).isFalse()
    }

    @Test
    fun `require succeeds for an allowed pair`() {
        RolePermissions.require(Role.ADMIN, Permission.MANAGE_SETTINGS)
        RolePermissions.require(Role.INVENTOR, Permission.BILLING)
    }

    @Test
    fun `require throws PermissionDeniedException for a denied pair`() {
        val error = assertThrows(PermissionDeniedException::class.java) {
            RolePermissions.require(Role.INVENTOR, Permission.MANAGE_SETTINGS)
        }
        assertThat(error.role).isEqualTo(Role.INVENTOR)
        assertThat(error.permission).isEqualTo(Permission.MANAGE_SETTINGS)
        assertThat(error.message).contains(Role.INVENTOR.name)
        assertThat(error.message).contains(Permission.MANAGE_SETTINGS.name)
    }

    @Test
    fun `fromStorage accepts canonical lowercase and uppercase values`() {
        assertThat(Role.fromStorage("admin")).isEqualTo(Role.ADMIN)
        assertThat(Role.fromStorage("ADMIN")).isEqualTo(Role.ADMIN)
        assertThat(Role.fromStorage("inventor")).isEqualTo(Role.INVENTOR)
        assertThat(Role.fromStorage("INVENTOR")).isEqualTo(Role.INVENTOR)
    }

    @Test
    fun `fromStorage rejects unknown values without trimming`() {
        for (value in listOf("owner", "", " admin", "admin ", "Admin")) {
            assertThrows(IllegalArgumentException::class.java) {
                Role.fromStorage(value)
            }
        }
    }
}
