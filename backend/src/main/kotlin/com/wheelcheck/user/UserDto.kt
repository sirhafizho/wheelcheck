package com.wheelcheck.user

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class UserProfileDto(
    val id: UUID,
    val name: String,
    val email: String,
    val reviewCount: Long,
    val createdAt: String
)

data class UserStatsDto(
    val reviewCount: Long,
    val placesAdded: Long
)

data class UpdateProfileRequest(
    @field:NotBlank(message = "Name is required")
    @field:Size(min = 1, max = 100, message = "Name must be between 1 and 100 characters")
    val name: String
)
