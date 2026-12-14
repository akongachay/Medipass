package vn.medipass;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api")
class AccountLifecycleController {
    private final AccountRepository accounts;
    private final AuthLifecycleService lifecycle;
    private final CryptoService crypto;
    private final AuditService audit;
    private final ShareSessionRepository shares;
    private final DoctorContributionRepository contributions;
    private final FcmPushService push;

    AccountLifecycleController(AccountRepository accounts, AuthLifecycleService lifecycle,
            CryptoService crypto, AuditService audit,
            ShareSessionRepository shares, DoctorContributionRepository contributions,
            FcmPushService push) {
        this.accounts = accounts;
        this.lifecycle = lifecycle;
        this.crypto = crypto;
        this.audit = audit;
        this.shares = shares;
        this.contributions = contributions;
        this.push = push;
    }

    @PostMapping(path = "/auth/register", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<AuthLifecycleService.RegistrationResult> register(
            @RequestParam @Email @NotBlank String email,
            @RequestParam @Size(min = 12, max = 128) String password,
            @RequestParam @NotBlank @Size(max = 120) String fullName,
            @RequestParam String accountType,
            @RequestParam(required = false) String facilityName,
            @RequestParam(required = false) String licenseNumber,
            @RequestParam boolean privacyConsent,
            @RequestPart(required = false) MultipartFile licenseDocument) {
        return ResponseEntity.accepted().body(
                lifecycle.startRegistration(email, password, fullName, accountType, facilityName, licenseNumber,
                        privacyConsent, licenseDocument));
    }

    @PostMapping("/auth/register/verify")
    ResponseEntity<AuthLifecycleService.RegistrationResult> verifyRegistration(@RequestBody OtpInput input) {
        return ResponseEntity.ok(lifecycle.verifyEmail(input.email(), input.code()));
    }

    @PostMapping("/auth/register/resend")
    ResponseEntity<AuthLifecycleService.RegistrationResult> resendRegistration(@RequestBody EmailInput input) {
        return ResponseEntity.accepted().body(lifecycle.resendVerification(input.email()));
    }

    @PostMapping("/auth/password/reset/start")
    ResponseEntity<AuthLifecycleService.RegistrationResult> startPasswordReset(@RequestBody EmailInput input) {
        return ResponseEntity.accepted().body(lifecycle.startPasswordReset(input.email()));
    }

    @PostMapping("/auth/password/reset/complete")
    ResponseEntity<AuthLifecycleService.RegistrationResult> completePasswordReset(
            @RequestBody PasswordResetInput input) {
        return ResponseEntity.ok(lifecycle.completePasswordReset(input.email(), input.code(), input.newPassword()));
    }

    @PostMapping("/auth/account/closure-request")
    @PreAuthorize("isAuthenticated()")
    ResponseEntity<Map<String, String>> requestClosure(Authentication authentication) {
        lifecycle.requestClosure(authentication.getName());
        return ResponseEntity.accepted().body(Map.of("status", "closure_requested"));
    }

    @GetMapping("/admin/accounts")
    @PreAuthorize("hasRole('ADMIN')")
    List<AccountView> accounts(@RequestParam(required = false) String status,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String query) {
        AccountStatus statusFilter = parseStatus(status);
        AccountRole roleFilter = parseRole(role);
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        return accounts.findAllByOrderByCreatedAtDesc().stream()
                .filter(account -> statusFilter == null || account.status == statusFilter)
                .filter(account -> roleFilter == null || account.role == roleFilter)
                .filter(account -> needle.isEmpty() || account.email.toLowerCase(Locale.ROOT).contains(needle)
                        || account.fullName.toLowerCase(Locale.ROOT).contains(needle)
                        || (account.licenseNumber != null
                                && account.licenseNumber.toLowerCase(Locale.ROOT).contains(needle)))
                .filter(account -> account.status != AccountStatus.CLOSED)
                .map(this::view)
                .toList();
    }

    @GetMapping("/admin/accounts/{id}/license-document")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    ResponseEntity<byte[]> licenseDocument(@PathVariable Long id) {
        Account account = getAccount(id);
        if (account.role != AccountRole.DOCTOR || account.encryptedLicenseDocument == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "License document not found.");
        }
        byte[] content = Base64.getDecoder().decode(crypto.decrypt(account.encryptedLicenseDocument));
        MediaType type = MediaType.parseMediaType(account.licenseDocumentType);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + account.licenseDocumentName.replace("\"", "") + "\"")
                .contentType(type)
                .body(content);
    }

    @PostMapping("/admin/accounts/{id}/doctor/approve")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    AccountView approveDoctor(@PathVariable Long id, Authentication admin) {
        Account account = getAccount(id);
        requireDoctorReview(account);
        account.status = AccountStatus.ACTIVE;
        account.doctorVerifiedAt = Instant.now();
        account.reviewNote = null;
        account.updatedAt = Instant.now();
        audit.append(admin.getName(), account.email, "DOCTOR_VERIFIED", account.licenseNumber);
        return view(accounts.save(account));
    }

    @PostMapping("/admin/accounts/{id}/doctor/reject")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    AccountView rejectDoctor(@PathVariable Long id, @RequestBody ReviewInput input, Authentication admin) {
        Account account = getAccount(id);
        requireDoctorReview(account);
        account.status = AccountStatus.DOCTOR_REJECTED;
        account.reviewNote = requiredReason(input.reason());
        account.updatedAt = Instant.now();
        audit.append(admin.getName(), account.email, "DOCTOR_VERIFICATION_REJECTED", account.reviewNote);
        return view(accounts.save(account));
    }

    @PostMapping("/admin/accounts/{id}/suspend")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    AccountView suspend(@PathVariable Long id, @RequestBody ReviewInput input, Authentication admin) {
        Account account = getAccount(id);
        if (account.role == AccountRole.ADMIN || account.status == AccountStatus.CLOSED
                || account.status == AccountStatus.SUSPENDED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This account cannot be suspended.");
        }
        Instant now = Instant.now();
        account.statusBeforeSuspension = account.status;
        account.status = AccountStatus.SUSPENDED;
        account.reviewNote = requiredReason(input.reason());
        account.updatedAt = now;
        String revokeReason = "Tài khoản đã bị quản trị viên tạm khóa";
        for (ShareSession share : shares.findByDoctor(account.email)) {
            ShareStatus current = share.effectiveStatus(now);
            if (current == ShareStatus.PENDING_APPROVAL || current == ShareStatus.ACTIVE) {
                ShareSessionSupport.revokeAndCancelPending(share, contributions, revokeReason, now);
                push.notifyUser(share.owner, "SHARE_REVOKED", "Phiên chia sẻ đã tự động thu hồi",
                        "Phiên chia sẻ với bác sĩ " + account.fullName
                                + " đã bị thu hồi do tài khoản bác sĩ bị tạm khóa.",
                        share.id);
            }
        }
        for (ShareSession share : shares.findByOwner(account.email)) {
            ShareStatus current = share.effectiveStatus(now);
            if (current == ShareStatus.AWAITING_SCAN || current == ShareStatus.PENDING_APPROVAL
                    || current == ShareStatus.ACTIVE) {
                ShareSessionSupport.revokeAndCancelPending(share, contributions, revokeReason, now);
                if (share.doctor != null && !share.doctor.isBlank()) {
                    push.notifyUser(share.doctor, "SHARE_REVOKED", "Phiên chia sẻ đã tự động thu hồi",
                            "Phiên chia sẻ đã bị thu hồi do tài khoản bệnh nhân bị tạm khóa.", share.id);
                }
            }
        }
        audit.append(admin.getName(), account.email, "ACCOUNT_SUSPENDED", account.reviewNote);
        return view(accounts.save(account));
    }

    @PostMapping("/admin/accounts/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    AccountView reactivate(@PathVariable Long id, Authentication admin) {
        Account account = getAccount(id);
        if (account.status != AccountStatus.SUSPENDED && account.status != AccountStatus.CLOSURE_REQUESTED
                && account.status != AccountStatus.DOCTOR_REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This account is not eligible for reactivation.");
        }
        account.status = account.role == AccountRole.DOCTOR && account.doctorVerifiedAt == null
                ? AccountStatus.PENDING_DOCTOR_REVIEW
                : AccountStatus.ACTIVE;
        account.statusBeforeSuspension = null;
        account.statusBeforeClosure = null;
        account.reviewNote = null;
        account.updatedAt = Instant.now();
        audit.append(admin.getName(), account.email, "ACCOUNT_REACTIVATED", account.status.name());
        return view(accounts.save(account));
    }

    @PostMapping("/admin/accounts/{id}/close")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    AccountView close(@PathVariable Long id, Authentication admin) {
        Account account = getAccount(id);
        if (account.status != AccountStatus.CLOSURE_REQUESTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only requested account closures can be confirmed.");
        }
        account.status = AccountStatus.CLOSED;
        account.clearOtp();
        account.updatedAt = Instant.now();
        audit.append(admin.getName(), account.email, "ACCOUNT_CLOSED", "account disabled; retained for records policy");
        return view(accounts.save(account));
    }

    private Account getAccount(Long id) {
        return accounts.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found."));
    }

    private static void requireDoctorReview(Account account) {
        if (account.role != AccountRole.DOCTOR || account.status != AccountStatus.PENDING_DOCTOR_REVIEW
                || account.encryptedLicenseDocument == null || account.licenseNumber == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Doctor application is not awaiting review.");
        }
    }

    private AccountView view(Account account) {
        return new AccountView(account.id, account.email, account.fullName, account.role.name(),
                account.status.name(), account.facilityName, account.licenseNumber, account.licenseDocumentName,
                account.licenseDocumentType, account.encryptedLicenseDocument != null,
                account.reviewNote, account.createdAt, account.emailVerifiedAt, account.doctorVerifiedAt);
    }

    private static AccountStatus parseStatus(String value) {
        if (value == null || value.isBlank())
            return null;
        try {
            return AccountStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown account status.");
        }
    }

    private static AccountRole parseRole(String value) {
        if (value == null || value.isBlank())
            return null;
        try {
            return AccountRole.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown account role.");
        }
    }

    private static String requiredReason(String reason) {
        if (reason == null || reason.isBlank() || reason.trim().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Enter a review reason (maximum 500 characters).");
        }
        return reason.trim();
    }

    record EmailInput(@Email @NotBlank String email) {
    }

    record OtpInput(@Email @NotBlank String email, @NotBlank @Size(min = 6, max = 6) String code) {
    }

    record PasswordResetInput(@Email @NotBlank String email, @NotBlank @Size(min = 6, max = 6) String code,
            @NotBlank @Size(min = 12, max = 128) String newPassword) {
    }

    record ReviewInput(@NotBlank @Size(max = 500) String reason) {
    }

    record AccountView(Long id, String email, String fullName, String role, String status, String facilityName,
            String licenseNumber, String licenseDocumentName, String licenseDocumentType,
            boolean hasLicenseDocument, String reviewNote, Instant createdAt,
            Instant emailVerifiedAt, Instant doctorVerifiedAt) {
    }
}
