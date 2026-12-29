package com.wheelcheck.config

import com.wheelcheck.auth.JwtAuthFilter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfig(
    private val jwtAuthFilter: JwtAuthFilter
) {

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .cors { }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { auth ->
                auth
                    // Public endpoints
                    .requestMatchers(HttpMethod.GET, "/api/places", "/api/places/search", "/api/places/filters", "/api/places/nearby", "/api/places/semantic-search").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/places/{id}", "/api/places/{id}/reports", "/api/places/{id}/enrichment").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/places/nearby").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/places/my").authenticated()
                    .requestMatchers(HttpMethod.PUT, "/api/places/{id}").authenticated()
                    .requestMatchers(HttpMethod.DELETE, "/api/places/{id}").authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/places").authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/reviews", "/api/reviews/**").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/reviews").authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/reviews/*/photos").authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/comments/**").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/photos", "/api/photos/**").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/photos/upload").authenticated()
                    .requestMatchers("/api/auth/**").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/users/*/stats").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/favorites/*/status").permitAll()
                    .requestMatchers("/uploads/**").permitAll()

                    // Authenticated endpoints
                    .requestMatchers(HttpMethod.GET, "/api/users/me").authenticated()
                    .requestMatchers("/api/admin/**").authenticated()

                    // Swagger/OpenAPI
                    .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()

                    // All other endpoints require authentication
                    .anyRequest().authenticated()
            }
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter::class.java)

        return http.build()
    }
}
