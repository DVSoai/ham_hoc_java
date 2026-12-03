package vn.hamhoc.common.security;

import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.common.error.ErrorCode;

@Configuration(proxyBeanMethods = false)
@ImportAutoConfiguration(exclude = UserDetailsServiceAutoConfiguration.class)
public class SecurityConfig {

    @Bean
    AuthenticationEntryPoint authenticationEntryPoint(SecurityErrorWriter errorWriter) {
        return (request, response, exception) ->
                errorWriter.write(response, ErrorCode.UNAUTHORIZED);
    }

    @Bean
    AccessDeniedHandler accessDeniedHandler(SecurityErrorWriter errorWriter) {
        return (request, response, exception) ->
                errorWriter.write(response, ErrorCode.FORBIDDEN);
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtService jwtService,
            UserRepository users,
            AuthenticationEntryPoint authenticationEntryPoint,
            AccessDeniedHandler accessDeniedHandler
    ) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterBefore(new JwtAuthFilter(jwtService, users), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers("/v1/auth/guest", "/v1/auth/refresh",
                                "/v1/auth/login", "/v1/auth/login/google", "/v1/auth/forgot-password", "/v1/auth/reset-password")
                        .permitAll()
                        .requestMatchers(HttpMethod.DELETE, "/v1/me").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/admin/content/import").hasAnyRole("EDITOR", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/v1/admin/content/releases").hasAnyRole("EDITOR", "ADMIN")
                        .requestMatchers("/admin/**", "/v1/admin/content/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .build();
    }
}