package vn.medipass;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;

@Component
class AdminAccountBootstrap implements ApplicationRunner {
    private final AccountRepository accounts;
    private final PasswordEncoder passwords;
    private final String email;
    private final String password;

    AdminAccountBootstrap(AccountRepository accounts, PasswordEncoder passwords,
                          @Value("${medipass.bootstrap-admin-email:}") String email,
                          @Value("${medipass.bootstrap-admin-password:}") String password) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.email = email.trim().toLowerCase(Locale.ROOT);
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (email.isBlank() && password.isBlank()) return;
        if (email.isBlank() || password.isBlank() || password.length() < 16) {
            throw new IllegalStateException("Configure both MEDIPASS_BOOTSTRAP_ADMIN_EMAIL and a password of at least 16 characters.");
        }
        accounts.findByEmailIgnoreCase(email).ifPresentOrElse(account -> {
            if (account.role != AccountRole.ADMIN || account.status != AccountStatus.ACTIVE) {
                throw new IllegalStateException("The configured bootstrap administrator email belongs to a non-active admin account.");
            }
        }, () -> {
            Instant now = Instant.now();
            Account admin = new Account();
            admin.email = email;
            admin.passwordHash = passwords.encode(password);
            admin.fullName = "MediPass Administrator";
            admin.role = AccountRole.ADMIN;
            admin.status = AccountStatus.ACTIVE;
            admin.emailVerifiedAt = now;
            admin.createdAt = now;
            admin.updatedAt = now;
            accounts.save(admin);
        });
    }
}
