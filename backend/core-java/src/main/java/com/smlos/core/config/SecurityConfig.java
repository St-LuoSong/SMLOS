package com.smlos.core.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smlos.core.common.ApiResponse;
import com.smlos.core.mapper.SysUserMapper;
import com.smlos.core.mapper.UserSessionMapper;
import com.smlos.core.security.JwtAuthenticationFilter;
import com.smlos.core.security.JwtTokenService;
import com.smlos.core.security.TokenBlacklistService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final SmlosProperties properties;
    private final ObjectProvider<JwtTokenService> jwtTokenServiceProvider;
    private final ObjectProvider<TokenBlacklistService> tokenBlacklistServiceProvider;
    private final ObjectProvider<SysUserMapper> sysUserMapperProvider;
    private final ObjectProvider<UserSessionMapper> userSessionMapperProvider;
    private final ObjectMapper objectMapper;

    public SecurityConfig(
            SmlosProperties properties,
            ObjectProvider<JwtTokenService> jwtTokenServiceProvider,
            ObjectProvider<TokenBlacklistService> tokenBlacklistServiceProvider,
            ObjectProvider<SysUserMapper> sysUserMapperProvider,
            ObjectProvider<UserSessionMapper> userSessionMapperProvider,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.jwtTokenServiceProvider = jwtTokenServiceProvider;
        this.tokenBlacklistServiceProvider = tokenBlacklistServiceProvider;
        this.sysUserMapperProvider = sysUserMapperProvider;
        this.userSessionMapperProvider = userSessionMapperProvider;
        this.objectMapper = objectMapper;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain internalCallbackSecurityFilterChain(HttpSecurity http) throws Exception {
        String internalToken = properties.aiPython() != null ? properties.aiPython().internalToken() : "";
        http
                .securityMatcher("/internal/v1/callbacks/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new InternalTokenFilter(internalToken), UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INTERNAL"));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write(objectMapper.writeValueAsString(
                                    ApiResponse.error(40100, "未登录或登录已过期")
                            ));
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write(objectMapper.writeValueAsString(
                                    ApiResponse.error(40300, "无权访问该资源")
                            ));
                        })
                )
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(
                                "/api/health",
                                "/api/v1/system/meta",
                                "/api/v1/auth/register",
                                "/api/v1/auth/login",
                                "/api/v1/auth/refresh",
                                "/actuator/health",
                                "/actuator/info"
                        ).permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                );

        JwtTokenService jwtTokenService = jwtTokenServiceProvider.getIfAvailable();
        TokenBlacklistService tokenBlacklistService = tokenBlacklistServiceProvider.getIfAvailable();
        if (jwtTokenService != null && tokenBlacklistService != null) {
            JwtAuthenticationFilter jwtFilter = new JwtAuthenticationFilter(
                    jwtTokenService,
                    tokenBlacklistService,
                    sysUserMapperProvider,
                    userSessionMapperProvider,
                    objectMapper
            );
            http.addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = properties.cors() != null && properties.cors().allowedOrigins() != null
                ? properties.cors().allowedOrigins()
                : List.of("http://localhost:5173");
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
