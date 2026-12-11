package vn.medipass;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AuthLifecycleServiceTest {
    private AccountRepository accounts;
    private PasswordEncoder passwords;
    private EmailOtpSender emailSender;
    private AuthLifecycleService service;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountRepository.class);
        passwords = mock(PasswordEncoder.class);
        emailSender = mock(EmailOtpSender.class);
        when(passwords.encode(anyString())).thenReturn("encoded-password");
        when(accounts.save(any(Account.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service = new AuthLifecycleService(
            accounts,
            passwords,
            new CryptoService("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="),
            emailSender,
            mock(AuditService.class),
            mock(PrivacyConsentLedger.class)
        );
    }

    @Test
    void patientAccountBecomesActiveOnlyAfterEmailOtpVerification() {
        when(accounts.findByEmailIgnoreCase("patient@example.test")).thenReturn(Optional.empty());

        AuthLifecycleService.RegistrationResult started = service.startRegistration(
            "Patient@Example.Test", "StrongPassword123", "Test Patient", "PATIENT", null, null, true, null
        );
        Account account = accountSavedByRepository();
        String code = otpSentTo("patient@example.test");
        assertEquals(AccountStatus.PENDING_EMAIL, account.status);
        assertFalse(started.message().contains(code));

        when(accounts.findByEmailIgnoreCase("patient@example.test")).thenReturn(Optional.of(account));
        AuthLifecycleService.RegistrationResult verified = service.verifyEmail("patient@example.test", code);

        assertEquals(AccountStatus.ACTIVE, account.status);
        assertTrue(verified.message().contains("sign in"));
        assertEquals("patient@example.test", account.email);
    }

    @Test
    void doctorAccountRemainsBlockedUntilAdminReviewAfterEmailOtp() {
        when(accounts.findByEmailIgnoreCase("doctor@example.test")).thenReturn(Optional.empty());
        byte[] pngSignature = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        MockMultipartFile proof = new MockMultipartFile(
            "licenseDocument", "license.png", "image/png", pngSignature
        );
        service.startRegistration(
            "doctor@example.test", "StrongPassword123", "Test Doctor", "DOCTOR", "City Clinic", "LIC-123", true, proof
        );
        Account account = accountSavedByRepository();
        String code = otpSentTo("doctor@example.test");

        when(accounts.findByEmailIgnoreCase("doctor@example.test")).thenReturn(Optional.of(account));
        AuthLifecycleService.RegistrationResult verified = service.verifyEmail("doctor@example.test", code);

        assertEquals(AccountStatus.PENDING_DOCTOR_REVIEW, account.status);
        assertFalse(account.canAuthenticate());
        assertTrue(verified.message().contains("administrator review"));
        assertTrue(account.encryptedLicenseDocument != null);
    }

    private Account accountSavedByRepository() {
        var captor = org.mockito.ArgumentCaptor.forClass(Account.class);
        verify(accounts, atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    private String otpSentTo(String email) {
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(emailSender).send(eq(email), captor.capture(), anyString());
        return captor.getValue();
    }
}
