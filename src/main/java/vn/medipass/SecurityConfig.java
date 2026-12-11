package vn.medipass;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean FilterRegistrationBean<AccountStatusFilter> disableAccountFilterServletRegistration(AccountStatusFilter filter) {
        FilterRegistrationBean<AccountStatusFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean SecurityFilterChain security(HttpSecurity http, AccountStatusFilter accountStatusFilter,
            SecurityAlertService securityAlerts,
            TrustedDeviceRepository trustedDevices,
            @Value("${medipass.webauthn-rp-id}") String rpId,
            @Value("${medipass.webauthn-origin}") String origin) throws Exception {
        var csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null);
        http.csrf(csrf -> csrf.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()).csrfTokenRequestHandler(csrfHandler))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/", "/index.html", "/api/health", "/api/auth/login", "/error", "/favicon.ico", "/webauthn/**", "/login/**").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/records/**", "/api/shares/**").authenticated()
                .requestMatchers("/api/auth/me", "/api/auth/passkeys/**").authenticated()
                .anyRequest().permitAll())
            .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), request -> request.getRequestURI().startsWith("/api/")))
            .formLogin(form -> form.loginPage("/index.html").loginProcessingUrl("/api/auth/login").successHandler((req,res,auth) -> {
                String deviceId = req.getHeader("X-MediPass-Device-ID");
                if (deviceId != null && !trustedDevices.existsByOwnerAndId(auth.getName(), deviceId)) {
                    securityAlerts.record("LOGIN_NEW_DEVICE", "MEDIUM", auth.getName(),
                        "Successful login from a new device and IP " + req.getRemoteAddr() + ".");
                }
                res.setStatus(200);
                res.setContentType("application/json");
                res.getWriter().write("{\"ok\":true}");
            }).failureHandler((req,res,ex) -> {
                String email = req.getParameter("username");
                String source = email == null || email.isBlank() ? "unknown" : email.trim().toLowerCase(java.util.Locale.ROOT);
                securityAlerts.record("LOGIN_FAILURE", "MEDIUM", source,
                    "Đăng nhập thất bại từ địa chỉ " + req.getRemoteAddr() + ".");
                res.setStatus(401);
                res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"Email hoặc mật khẩu không đúng\"}");
            }))
            .logout(logout -> logout.logoutUrl("/api/auth/logout").logoutSuccessHandler((req,res,auth) -> res.setStatus(204)))
            .webAuthn(web -> web.rpName("MediPass").rpId(rpId).allowedOrigins(origin))
            .addFilterBefore(accountStatusFilter, AuthorizationFilter.class);
        return http.build();
    }
}
