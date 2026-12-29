package com.wheelcheck.auth

import com.fasterxml.jackson.databind.ObjectMapper
import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.math.BigInteger
import java.net.URI
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

@Component
class JwtTokenProvider(
    @Value("\${app.jwt.secret}") private val jwtSecret: String,
    @Value("\${app.jwt.expiration:86400}") private val jwtExpiration: Long,
    @Value("\${app.supabase.url:}") private val supabaseUrl: String = ""
) {
    private val logger = LoggerFactory.getLogger(JwtTokenProvider::class.java)
    private val objectMapper = ObjectMapper()
    private val jwksCache = ConcurrentHashMap<String, PublicKey>()

    @Volatile
    private var lastJwksFetchMs: Long = 0L
    private val jwksRefreshCooldownMs = 300_000L // 5 minutes

    private val key: SecretKey by lazy {
        Keys.hmacShaKeyFor(jwtSecret.toByteArray())
    }

    private fun expectedSupabaseIssuer(): String =
        "${supabaseUrl.trimEnd('/')}/auth/v1"

    private fun getSupabasePublicKey(kid: String?): PublicKey? {
        if (supabaseUrl.isBlank()) return null

        if (kid != null) {
            jwksCache[kid]?.let { return it }
        } else if (jwksCache.isNotEmpty()) {
            return jwksCache.values.first()
        }

        val now = System.currentTimeMillis()
        if (jwksCache.isEmpty() || (now - lastJwksFetchMs) >= jwksRefreshCooldownMs) {
            refreshSupabaseJwks(now)
        }

        return if (kid != null) {
            jwksCache[kid] ?: jwksCache.values.firstOrNull()
        } else {
            jwksCache.values.firstOrNull()
        }
    }

    @Synchronized
    private fun refreshSupabaseJwks(now: Long) {
        if (jwksCache.isNotEmpty() && (now - lastJwksFetchMs) < jwksRefreshCooldownMs) {
            return
        }
        lastJwksFetchMs = now
        try {
            val jwksUrl = "${supabaseUrl.trimEnd('/')}/auth/v1/.well-known/jwks.json"
            val connection = URI(jwksUrl).toURL().openConnection().apply {
                connectTimeout = 5000
                readTimeout = 5000
            }
            val json = connection.getInputStream().bufferedReader().use { it.readText() }
            val jwks = objectMapper.readTree(json)
            val keysNode = jwks["keys"] ?: return

            val params = AlgorithmParameters.getInstance("EC")
            params.init(ECGenParameterSpec("secp256r1"))
            val ecSpec = params.getParameterSpec(ECParameterSpec::class.java)
            val keyFactory = KeyFactory.getInstance("EC")

            val refreshed = mutableMapOf<String, PublicKey>()
            for (keyNode in keysNode) {
                if (keyNode["kty"]?.asText() != "EC") continue
                val xBytes = Base64.getUrlDecoder().decode(keyNode["x"].asText())
                val yBytes = Base64.getUrlDecoder().decode(keyNode["y"].asText())
                val point = ECPoint(BigInteger(1, xBytes), BigInteger(1, yBytes))
                val pubKey = keyFactory.generatePublic(ECPublicKeySpec(point, ecSpec))
                val kid = keyNode["kid"]?.asText()?.takeIf { it.isNotBlank() } ?: "default-${refreshed.size}"
                refreshed[kid] = pubKey
            }
            if (refreshed.isNotEmpty()) {
                jwksCache.clear()
                jwksCache.putAll(refreshed)
            }
        } catch (e: Exception) {
            logger.warn("Failed to fetch Supabase JWKS public keys: ${e.message}")
        }
    }

    private fun extractHeaderFields(token: String): Pair<String?, String?> {
        return try {
            val headerPart = token.substringBefore('.')
            val headerJson = String(Base64.getUrlDecoder().decode(headerPart))
            val node = objectMapper.readTree(headerJson)
            node["alg"]?.asText() to node["kid"]?.asText()
        } catch (_: Exception) {
            null to null
        }
    }

    fun generateToken(userId: UUID, email: String, role: String): String {
        val now = Instant.now()
        val expiryDate = now.plus(jwtExpiration, ChronoUnit.SECONDS)

        return Jwts.builder()
            .subject(userId.toString())
            .claim("email", email)
            .claim("role", role)
            .issuedAt(Date.from(now))
            .expiration(Date.from(expiryDate))
            .signWith(key)
            .compact()
    }

    fun getUserIdFromToken(token: String): UUID? {
        return try {
            val claims = parseToken(token)
            UUID.fromString(claims.subject)
        } catch (e: Exception) {
            null
        }
    }

    fun extractRole(token: String): String? {
        return try {
            parseToken(token).get("role", String::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getEmailFromToken(token: String): String? {
        return try {
            parseToken(token).get("email", String::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getUserMetadata(token: String): Map<*, *>? {
        return try {
            parseToken(token).get("user_metadata", Map::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun isSupabaseEmailVerified(token: String): Boolean {
        return try {
            val claims = parseToken(token)
            val direct = claims["email_verified"] as? Boolean
            if (direct != null) return direct
            val userMeta = claims.get("user_metadata", Map::class.java)
            (userMeta?.get("email_verified") as? Boolean) == true
        } catch (_: Exception) {
            false
        }
    }

    fun isSupabaseAnonymous(token: String): Boolean {
        return try {
            (parseToken(token)["is_anonymous"] as? Boolean) == true
        } catch (_: Exception) {
            true
        }
    }

    fun validateToken(token: String): Boolean {
        return try {
            parseToken(token)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun isSupabaseToken(token: String): Boolean {
        if (supabaseUrl.isBlank()) return false
        val (alg, kid) = extractHeaderFields(token)
        if (alg == null || !alg.startsWith("ES")) return false
        val pubKey = getSupabasePublicKey(kid) ?: return false
        return try {
            parseWithSupabasePublicKey(token, pubKey)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun parseToken(token: String): Claims {
        val (alg, kid) = extractHeaderFields(token)
        if (supabaseUrl.isNotBlank() && alg != null && alg.startsWith("ES")) {
            val pubKey = getSupabasePublicKey(kid)
                ?: throw IllegalStateException("Supabase JWKS public key unavailable")
            return parseWithSupabasePublicKey(token, pubKey)
        }
        return parseWithSecretKey(token, key)
    }

    private fun parseWithSupabasePublicKey(token: String, publicKey: PublicKey): Claims {
        return Jwts.parser()
            .verifyWith(publicKey)
            .requireIssuer(expectedSupabaseIssuer())
            .requireAudience("authenticated")
            .build()
            .parseSignedClaims(token)
            .payload
    }

    private fun parseWithSecretKey(token: String, secretKey: SecretKey): Claims {
        return Jwts.parser()
            .verifyWith(secretKey)
            .build()
            .parseSignedClaims(token)
            .payload
    }
}
