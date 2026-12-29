package com.wheelcheck.user

import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.*

@Service
class UserService(
    private val userRepository: UserRepository,
    private val passwordEncoder: PasswordEncoder
) {

    @Transactional(readOnly = true)
    fun findById(id: UUID): User? {
        return userRepository.findById(id).orElse(null)
    }

    @Transactional(readOnly = true)
    fun findByEmail(email: String): User? {
        val normalized = email.trim().lowercase()
        return userRepository.findByEmailIgnoreCase(normalized)
            ?: userRepository.findByEmail(email.trim())
    }

    @Transactional
    fun createUser(email: String, password: String, name: String): User {
        val normalizedEmail = email.trim().lowercase()
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw IllegalArgumentException("Registration failed")
        }

        val user = User(
            email = normalizedEmail,
            passwordHash = passwordEncoder.encode(password),
            name = name.trim(),
            isVerified = false
        )

        return userRepository.save(user)
    }

    @Transactional
    fun verifyUser(userId: UUID) {
        val user = userRepository.findById(userId).orElse(null) ?: return
        val updated = user.copy(
            isVerified = true,
            updatedAt = Instant.now()
        )
        userRepository.save(updated)
    }

    @Transactional
    fun updateProfileName(userId: UUID, name: String): User {
        val user = userRepository.findById(userId).orElseThrow {
            NoSuchElementException("User not found")
        }
        val updated = user.copy(
            name = name.trim(),
            updatedAt = Instant.now()
        )
        return userRepository.save(updated)
    }

    @Transactional
    fun findOrCreateFromSupabase(
        id: UUID,
        email: String,
        name: String,
        emailVerified: Boolean = false
    ): User? {
        userRepository.findById(id).orElse(null)?.let { return it }

        val normalizedEmail = email.trim().lowercase()
        if (emailVerified) {
            userRepository.findByEmailIgnoreCase(normalizedEmail)?.let { existing ->
                return existing
            }
        } else {
            // Do not auto-link an unverified Supabase account to an existing email row
            if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
                return null
            }
        }

        return userRepository.save(
            User(
                id = id,
                email = normalizedEmail,
                passwordHash = null,
                name = name.trim().ifBlank { normalizedEmail.substringBefore("@") },
                isVerified = emailVerified
            )
        )
    }

    fun validatePassword(user: User, password: String): Boolean {
        return passwordEncoder.matches(password, user.passwordHash ?: "")
    }
}
