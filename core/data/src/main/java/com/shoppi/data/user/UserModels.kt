package com.shoppi.data.user

import com.shoppi.model.auth.Role

data class UserDraft(
    val displayName: String,
    val username: String,
    val email: String,
    val role: Role,
)

sealed interface UserMutationResult {
    data object Success : UserMutationResult

    data class Failure(
        val reason: UserFailure,
        val message: String,
    ) : UserMutationResult
}

enum class UserFailure {
    DUPLICATE_USERNAME,
    DUPLICATE_EMAIL,
    LAST_ADMIN,
    NOT_FOUND,
    STORAGE,
}
