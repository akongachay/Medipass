package vn.medipass;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
class AuthLifecycleService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final int MAX_DOCUMENT_BYTES = 5 * 1024 * 1024;
    private static final int MAX_OTP_ATTEMPTS = 5;
    private static final int MAX_OTP_SENDS_PER_HOUR = 5;
    private static final Duration OTP_LIFETIME = Duration.ofMinutes(10);
    private static final Duration OTP_RESEND_DELAY = Duration.ofSeconds(60);

    private final AccountRepository accounts;
    private final PasswordEncoder passwords;
    private final CryptoService crypto;
    private final EmailOtpSender emailSender;
    private final AuditService audit;
    private final PrivacyConsentLedger consentLedger;

    AuthLifecycleService(AccountRepository accounts, PasswordEncoder passwords, CryptoService crypto,
                         EmailOtpSender emailSender, AuditService audit, PrivacyConsentLedger consentLedger) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.crypto = crypto;
        this.emailSender = emailSender;
        this.audit = audit;
        this.consentLedger = consentLedger;
    }

    @Transactional
    RegistrationResult startRegistration(String rawEmail, String rawPassword, String rawName,
                                         String rawRole, String rawFacility, String rawLicense,
                                         boolean privacyConsent, MultipartFile proof) {
        String email = normalizeEmail(rawEmail);
        validatePassword(rawPassword);
        String name = requiredText(rawName, "Full name is required.", 120);
        if (!privacyConsent) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Explicit privacy consent is required.");
        }
        AccountRole role;
        try {
            role = AccountRole.valueOf(rawRole.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Account type must be PATIENT or DOCTOR.");
        }
        if (role == AccountRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Administrator accounts cannot self-register.");
        }

        String licenseNumber = null;
        String facilityName = null;
        String encryptedProof = null;
        String proofName = null;
        String proofType = null;
        if (role == AccountRole.DOCTOR) {
            facilityName = requiredText(rawFacility, "Medical facility name is required.", 160);
            licenseNumber = requiredText(rawLicense, "Medical license number is required.", 80);
            if (proof == null || proof.isEmpty() || proof.getSize() > MAX_DOCUMENT_BYTES) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload a license image or PDF no larger than 5 MB.");
            }
            proofType = proof.getContentType();
            if (!"image/jpeg".equals(proofType) && !"image/png".equals(proofType)
                && !"application/pdf".equals(proofType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "License document must be JPEG, PNG, or PDF.");
            }
            try {
                byte[] bytes = proof.getBytes();
                if (!validDocumentSignature(bytes, proofType)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The uploaded file does not match its declared type.");
                }
                encryptedProof = crypto.encrypt(Base64.getEncoder().encodeToString(bytes));
                proofName = safeFilename(proof.getOriginalFilename());
            } catch (IOException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not read the license document.", error);
            }
        }

        Instant now = Instant.now();
        Account account = accounts.findByEmailIgnoreCase(email).orElseGet(Account::new);
        if (account.id != null && account.status != AccountStatus.PENDING_EMAIL) {
            return new RegistrationResult("If the address can be registered, a verification code will be sent.");
        }
        if (account.id == null) {
            account.createdAt = now;
        }
        account.email = email;
        account.passwordHash = passwords.encode(rawPassword);
        account.fullName = name;
        account.facilityName = facilityName;
        account.role = role;
        account.status = AccountStatus.PENDING_EMAIL;
        account.licenseNumber = licenseNumber;
        account.encryptedLicenseDocument = encryptedProof;
        account.licenseDocumentName = proofName;
        account.licenseDocumentType = proofType;
        account.reviewNote = null;
        account.updatedAt = now;
        account.consentGivenAt = now;
        account.consentWithdrawnAt = null;
        account.consentPolicyVersion = PrivacyConsentPolicy.VERSION;
        account.consentPolicyHash = PrivacyConsentPolicy.hash();
        account.consentPolicyText = PrivacyConsentPolicy.TEXT;
        account.consentScopes = String.join(",", PrivacyConsentPolicy.SCOPES);
        issueOtp(account, "EMAIL_VERIFY", "email verification");
        accounts.save(account);
        consentLedger.accept(account.email);
        audit.append(account.email, account.email, "PRIVACY_CONSENT_ACCEPTED",
            account.consentPolicyVersion + "|" + account.consentPolicyHash);
        return new RegistrationResult("If the address can be registered, a verification code will be sent.");
    }

    @Transactional
    RegistrationResult resendVerification(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        accounts.findByEmailIgnoreCase(email)
            .filter(account -> account.status == AccountStatus.PENDING_EMAIL)
            .ifPresent(account -> issueOtp(account, "EMAIL_VERIFY", "email verification"));
        return new RegistrationResult("If verification is pending, a new code will be sent.");
    }

    @Transactional(noRollbackFor = OtpValidationException.class)
    RegistrationResult verifyEmail(String rawEmail, String code) {
        Account account = findAccount(rawEmail);
        verifyOtp(account, code, "EMAIL_VERIFY");
        Instant now = Instant.now();
        account.emailVerifiedAt = now;
        account.status = account.role == AccountRole.DOCTOR
            ? AccountStatus.PENDING_DOCTOR_REVIEW
            : AccountStatus.ACTIVE;
        account.updatedAt = now;
        account.clearOtp();
        accounts.save(account);
        audit.append(account.email, account.email, "ACCOUNT_EMAIL_VERIFIED", account.role.name());
        return new RegistrationResult(account.status == AccountStatus.ACTIVE
            ? "Email verified. You can now sign in."
            : "Email verified. Your doctor application is waiting for administrator review.");
    }

    @Transactional
    RegistrationResult startPasswordReset(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        accounts.findByEmailIgnoreCase(email)
            .filter(Account::canAuthenticate)
            .ifPresent(account -> issueOtp(account, "PASSWORD_RESET", "password reset"));
        return new RegistrationResult("If an active account uses that address, a reset code will be sent.");
    }

    @Transactional(noRollbackFor = OtpValidationException.class)
    RegistrationResult completePasswordReset(String rawEmail, String code, String newPassword) {
        validatePassword(newPassword);
        Account account = findAccount(rawEmail);
        verifyOtp(account, code, "PASSWORD_RESET");
        account.passwordHash = passwords.encode(newPassword);
        account.updatedAt = Instant.now();
        account.clearOtp();
        accounts.save(account);
        audit.append(account.email, account.email, "ACCOUNT_PASSWORD_RESET", "self-service");
        return new RegistrationResult("Password updated. Sign in with your new password.");
    }

    @Transactional
    void requestClosure(String email) {
        Account account = findAccount(email);
        if (!account.canAuthenticate() || account.role == AccountRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This account cannot request closure.");
        }
        account.statusBeforeClosure = account.status;
        account.status = AccountStatus.CLOSURE_REQUESTED;
        account.updatedAt = Instant.now();
        accounts.save(account);
        audit.append(email, email, "ACCOUNT_CLOSURE_REQUESTED", account.role.name());
    }

    private void issueOtp(Account account, String purpose, String messagePurpose) {
        Instant now = Instant.now();
        if (account.otpWindowStartedAt == null
            || account.otpWindowStartedAt.isBefore(now.minus(Duration.ofHours(1)))) {
            account.otpWindowStartedAt = now;
            account.otpSendCount = 0;
        }
        if (account.otpSendCount >= MAX_OTP_SENDS_PER_HOUR) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many verification codes requested. Try again later.");
        }
        if (account.otpLastSentAt != null && account.otpLastSentAt.plus(OTP_RESEND_DELAY).isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait before requesting another verification code.");
        }
        int value = RANDOM.nextInt(1_000_000);
        String code = String.format(Locale.ROOT, "%06d", value);
        account.otpHash = crypto.hmacSha256(account.email + ":" + purpose + ":" + code);
        account.otpPurpose = purpose;
        account.otpExpiresAt = now.plus(OTP_LIFETIME);
        account.otpLastSentAt = now;
        account.otpAttempts = 0;
        account.otpSendCount++;
        account.updatedAt = now;
        emailSender.send(account.email, code, messagePurpose);
    }

    private void verifyOtp(Account account, String code, String purpose) {
        Instant now = Instant.now();
        if (!purpose.equals(account.otpPurpose) || account.otpHash == null
            || account.otpExpiresAt == null || account.otpExpiresAt.isBefore(now)) {
            throw new ResponseStatusException(HttpStatus.GONE, "Verification code is invalid or expired.");
        }
        if (account.otpAttempts >= MAX_OTP_ATTEMPTS) {
            throw new OtpValidationException(HttpStatus.TOO_MANY_REQUESTS, "Too many incorrect codes. Request a new code.");
        }
        account.otpAttempts++;
        String expected = account.otpHash;
        String actual = crypto.hmacSha256(account.email + ":" + purpose + ":" + (code == null ? "" : code.trim()));
        if (!MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
            actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            accounts.save(account);
            throw new OtpValidationException(HttpStatus.BAD_REQUEST, "Verification code is incorrect.");
        }
    }

    private Account findAccount(String rawEmail) {
        return accounts.findByEmailIgnoreCase(normalizeEmail(rawEmail))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid email or verification code."));
    }

    private static String normalizeEmail(String value) {
        if (value == null || !EMAIL.matcher(value.trim()).matches() || value.trim().length() > 254) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid email address.");
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static String requiredText(String value, String error, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.trim().length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, error);
        }
        return value.trim();
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.length() > 128
            || password.chars().noneMatch(Character::isUpperCase)
            || password.chars().noneMatch(Character::isLowerCase)
            || password.chars().noneMatch(Character::isDigit)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Password must be 12-128 characters and include uppercase, lowercase, and a number.");
        }
    }

    private static boolean validDocumentSignature(byte[] bytes, String contentType) {
        if ("image/jpeg".equals(contentType)) {
            return bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
        }
        if ("image/png".equals(contentType)) {
            byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
            if (bytes.length < signature.length) return false;
            for (int i = 0; i < signature.length; i++) if (bytes[i] != signature[i]) return false;
            return true;
        }
        return "application/pdf".equals(contentType) && bytes.length >= 5
            && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
    }

    private static String safeFilename(String original) {
        if (original == null || original.isBlank()) return "license-document";
        String base = original.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        return base.substring(0, Math.min(base.length(), 100));
    }

    record RegistrationResult(String message) {}

    static class OtpValidationException extends ResponseStatusException {
        OtpValidationException(HttpStatus status, String reason) {
            super(status, reason);
        }
    }
}
