package com.momentlink.api.auth.common.security

import com.momentlink.api.common.web.ErrorCode
import com.momentlink.api.common.web.ErrorResponseWriter
import com.momentlink.api.participant.security.ParticipantSessionAuthFilter
import org.slf4j.LoggerFactory
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

@Configuration
class SecurityConfig(
    private val jwtAuthFilter: JwtAuthFilter,
    private val participantSessionAuthFilter: ParticipantSessionAuthFilter,
    private val errorResponseWriter: ErrorResponseWriter,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val WHITELIST = arrayOf(
        // swagger
        "/swagger-ui.html",
        "/swagger-ui/**",
        "/v3/api-docs",
        "/v3/api-docs/**",

        // api
        "/api/v1/auth/login",
        "/api/v1/auth/callback/**",
        "/api/v1/auth/token/refresh",
        "/api/v1/storage/callback/**",
        "/error",


    )

    @Bean
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .cors { cors -> cors.configurationSource(corsConfigurationSource()) }
            .csrf { csrf -> csrf.disable() }
            .sessionManagement { session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            }
            .formLogin { formLogin -> formLogin.disable() }
            .httpBasic { httpBasic -> httpBasic.disable() }
            .logout { logout -> logout.disable() }
            .authorizeHttpRequests { authorize ->
                authorize
                    .requestMatchers(HttpMethod.POST, "/api/dev/events").permitAll()
                    .requestMatchers("/api/dev/**").denyAll()
                    .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                    .requestMatchers(*WHITELIST).permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/v1/events/access").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/v1/participant/*/session").permitAll()
                    .requestMatchers("/api/v1/participant/**").hasRole("PARTICIPANT")

                    // 나머지 호스트는 JWT 인증 사용
                    .anyRequest()
                    .hasRole("HOST")
            }

            .exceptionHandling { exception ->
                exception
                    // 시큐리티 단계 오류는 GlobalExceptionHandler에 닿지 않으므로 같은 형식으로 직접 응답한다.
                    .authenticationEntryPoint { _, response, _ ->
                        errorResponseWriter.write(response, ErrorCode.AUTHENTICATION_REQUIRED)
                    }
                    .accessDeniedHandler { request, response, _ ->
                        log.warn("[{}] {} {}", ErrorCode.ACCESS_DENIED.code, request.method, request.requestURI)
                        errorResponseWriter.write(response, ErrorCode.ACCESS_DENIED)
                    }
            }

        http
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter::class.java)
            .addFilterBefore(participantSessionAuthFilter, UsernamePasswordAuthenticationFilter::class.java)

        return http.build()
    }

    fun corsConfigurationSource(): CorsConfigurationSource {
        val config = CorsConfiguration().apply {
            allowedOrigins = listOf(
                "http://localhost:5173",
                "https://localhost:5173",
                "https://momentlink.org"
            )

            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            allowedHeaders = listOf(
                "Authorization",
                "Content-Type",
                "X-Event-Access-Key",
                "Idempotency-Key",
            )

            allowCredentials = true
            maxAge = 3600L
        }
        return UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/**", config)
        }
    }

    @Bean
    fun jwtAuthFilterRegistration(
        filter: JwtAuthFilter,
    ): FilterRegistrationBean<JwtAuthFilter> =
        FilterRegistrationBean(filter).apply {
            isEnabled = false
        }

    @Bean
    fun participantSessionAuthFilterRegistration(
        filter: ParticipantSessionAuthFilter,
    ): FilterRegistrationBean<ParticipantSessionAuthFilter> =
        FilterRegistrationBean(filter).apply {
            isEnabled = false
        }

}
