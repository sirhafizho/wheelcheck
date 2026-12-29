package com.wheelcheck.user

import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/users")
class UserController(
    private val userProfileService: UserProfileService,
    private val userService: UserService
) {
    @GetMapping("/me")
    fun getCurrentUser(authentication: Authentication): ResponseEntity<UserProfileDto> {
        val userId = UUID.fromString(authentication.name)
        val profile = userProfileService.getUserProfile(userId)
        return ResponseEntity.ok(profile)
    }

    @PutMapping("/me")
    fun updateCurrentUser(
        @Valid @RequestBody request: UpdateProfileRequest,
        authentication: Authentication
    ): ResponseEntity<UserProfileDto> {
        val userId = UUID.fromString(authentication.name)
        userService.updateProfileName(userId, request.name)
        val profile = userProfileService.getUserProfile(userId)
        return ResponseEntity.ok(profile)
    }

    @GetMapping("/{userId}/stats")
    fun getUserStats(@PathVariable userId: UUID): ResponseEntity<UserStatsDto> {
        val stats = userProfileService.getUserStats(userId)
        return ResponseEntity.ok(stats)
    }
}
