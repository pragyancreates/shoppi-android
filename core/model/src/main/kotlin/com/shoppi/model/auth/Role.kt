package com.shoppi.model.auth

enum class Role {
    ADMIN,
    INVENTOR,
    ;

    companion object {
        fun fromStorage(value: String): Role = when (value) {
            "admin", "ADMIN" -> ADMIN
            "inventor", "INVENTOR" -> INVENTOR
            else -> throw IllegalArgumentException("Unknown role: '$value'")
        }
    }
}

/** Mirrors ROLE_LABELS in web UserAccountMenu.tsx / UserList.tsx. */
fun Role.shellDisplayLabel(): String = when (this) {
    Role.ADMIN -> "Store Admin"
    Role.INVENTOR -> "Inventor"
}
