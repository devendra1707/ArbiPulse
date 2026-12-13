package com.sharkdelta.scanner.config;

import com.sharkdelta.scanner.repository.BotUserRepository;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtFilter) {
        this.jwtFilter = jwtFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public UserDetailsService userDetailsService(BotUserRepository userRepo) {
        return identifier -> {
            String normalized = identifier != null ? identifier.trim() : "";
            var user = userRepo.findByUsernameIgnoreCaseOrEmailIgnoreCaseOrMobileNumber(
                    normalized, normalized, normalized.replaceAll("[^0-9]", "")
            ).orElseThrow(() -> new UsernameNotFoundException("Operator not found"));
            return User.withUsername(user.getUsername())
                    .password(user.getPasswordHash())
                    .roles(user.getRole())
                    .build();
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(ct -> {})
                        .referrerPolicy(ref -> ref.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                )
                .authorizeHttpRequests(auth -> auth
                        // Public Dashboard & Market Scanner remain 100% open without login
                        .requestMatchers(
                                "/",
                                "/css/**",
                                "/js/**",
                                "/api/v1/scanner/snapshot",
                                "/api/v1/scanner/refresh",
                                "/api/v1/scanner/exchanges",
                                "/api/v1/scanner/ping",
                                "/api/v1/scanner/keep-alive",
                                "/api/v1/scanner/health",
                                "/api/v1/scanner/bot/auth/register",
                                "/api/v1/scanner/bot/auth/login",
                                "/api/v1/scanner/bot/auth/status"
                        ).permitAll()
                        // Auto-Trading Bot controls, logout & Security Audit logs require valid JWT
                        .requestMatchers("/api/v1/scanner/bot/**", "/api/v1/scanner/audit/**").authenticated()
                        .anyRequest().permitAll()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json");
                            response.getWriter().write("{\"error\":\"JWT_AUTH_REQUIRED\",\"message\":\"Valid JWT authentication required for Auto-Trade Bot\"}");
                        })
                )
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
