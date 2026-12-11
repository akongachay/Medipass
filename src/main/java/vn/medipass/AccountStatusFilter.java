package vn.medipass;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
class AccountStatusFilter extends OncePerRequestFilter {
    private final AccountRepository accounts;
    private final SecurityContextLogoutHandler logoutHandler = new SecurityContextLogoutHandler();

    AccountStatusFilter(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
            && !"anonymousUser".equals(authentication.getPrincipal())) {
            Account account = accounts.findByEmailIgnoreCase(authentication.getName()).orElse(null);
            boolean active = account != null && account.canAuthenticate();
            if (!active) {
                logoutHandler.logout(request, response, authentication);
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Account is not active.");
                return;
            }
            if (account.consentWithdrawnAt != null && !allowedAfterConsentWithdrawal(request)) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Privacy consent has been withdrawn.");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private static boolean allowedAfterConsentWithdrawal(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        return ("GET".equals(method) && ("/api/account/export".equals(path) || "/api/auth/me".equals(path)))
            || ("POST".equals(method) && ("/api/account/consent/accept".equals(path)
                || "/api/auth/logout".equals(path)))
            || ("DELETE".equals(method) && "/api/account".equals(path));
    }
}
