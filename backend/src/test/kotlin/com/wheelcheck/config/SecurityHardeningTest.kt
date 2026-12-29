package com.wheelcheck.config

import com.wheelcheck.auth.JwtTokenProvider
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.util.*

class SecurityHardeningTest {

    @Test
    fun `RateLimitConfig unwraps X-Forwarded-For only from internal proxy and picks rightmost public IP`() {
        val config = RateLimitConfig()

        val behindHfProxy = MockHttpServletRequest().apply {
            remoteAddr = "10.112.6.15"
            addHeader("X-Forwarded-For", "198.51.100.99, 203.0.113.42")
        }
        assertEquals("203.0.113.42", config.getClientIp(behindHfProxy))

        val directClientSpoofingXff = MockHttpServletRequest().apply {
            remoteAddr = "203.0.113.10"
            addHeader("X-Forwarded-For", "1.2.3.4")
        }
        assertEquals("203.0.113.10", config.getClientIp(directClientSpoofingXff))
    }

    @Test
    fun `DemoGuardFilter blocks demo admin from approving or rejecting pending places`() {
        val jwt = JwtTokenProvider(
            jwtSecret = "test-secret-key-for-testing-purpose-only-min-32-chars",
            jwtExpiration = 3600
        )
        val filter = DemoGuardFilter(jwt, demoGuardEnabled = true)
        val demoToken = jwt.generateToken(UUID.randomUUID(), "admin@wheelcheck.demo", "ADMIN")

        val approveReq = MockHttpServletRequest("POST", "/api/admin/places/${UUID.randomUUID()}/approve").apply {
            addHeader("Authorization", "Bearer $demoToken")
        }
        val approveRes = MockHttpServletResponse()
        filter.doFilter(approveReq, approveRes, FilterChain { _, _ -> fail("Should have blocked demo approve") })
        assertEquals(403, approveRes.status)

        val rejectReq = MockHttpServletRequest("POST", "/api/admin/places/${UUID.randomUUID()}/reject").apply {
            addHeader("Authorization", "Bearer $demoToken")
        }
        val rejectRes = MockHttpServletResponse()
        filter.doFilter(rejectReq, rejectRes, FilterChain { _, _ -> fail("Should have blocked demo reject") })
        assertEquals(403, rejectRes.status)
    }

    @Test
    fun `JwtTokenProvider rejects forged Supabase ES256 token when supabaseUrl is configured`() {
        val jwt = JwtTokenProvider(
            jwtSecret = "test-secret-key-for-testing-purpose-only-min-32-chars",
            jwtExpiration = 3600,
            supabaseUrl = "https://example.supabase.co"
        )
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"ES256","kid":"missing"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"${UUID.randomUUID()}","role":"ADMIN"}""".toByteArray())
        assertFalse(jwt.validateToken("$header.$payload.fakesig"))
        assertFalse(jwt.isSupabaseToken("$header.$payload.fakesig"))
    }
}
