package vn.medipass;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HealthFeaturesControllerTest {
    private PatientProfileRepository profiles;
    private HealthDocumentRepository documents;
    private HealthReminderRepository reminders;
    private DoctorContributionRepository contributions;
    private ShareSessionRepository shares;
    private CryptoService crypto;
    private HealthFeaturesController controller;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        profiles = mock(PatientProfileRepository.class);
        documents = mock(HealthDocumentRepository.class);
        reminders = mock(HealthReminderRepository.class);
        contributions = mock(DoctorContributionRepository.class);
        shares = mock(ShareSessionRepository.class);
        crypto = new CryptoService("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        controller = new HealthFeaturesController(
                profiles, documents, reminders, contributions, shares, crypto, mock(AuditService.class), json,
                mock(DeviceIdentityService.class));
    }

    @Test
    void profileIsEncryptedAtRestAndReturnedToItsOwner() {
        when(profiles.findById("patient@example.test")).thenReturn(Optional.empty());
        when(profiles.save(any(PatientProfile.class))).thenAnswer(invocation -> invocation.getArgument(0));

        controller.saveProfile(authentication("patient@example.test"), new HealthFeaturesController.ProfileInput(
                "A+", "Peanuts", "Asthma", "Inhaler", "Emergency Contact", "0900000000"));

        var saved = org.mockito.ArgumentCaptor.forClass(PatientProfile.class);
        verify(profiles).save(saved.capture());
        assertFalse(saved.getValue().encryptedPayload.contains("Peanuts"));
        when(profiles.findById("patient@example.test")).thenReturn(Optional.of(saved.getValue()));
        assertEquals("Peanuts", controller.getProfile(authentication("patient@example.test")).get("allergies"));
    }

    @Test
    void doctorOnlyReceivesDocumentsWithinAnApprovedShareScope() throws Exception {
        ShareSession share = activeShare(List.of("Xét nghiệm"));
        when(shares.findById("share-1")).thenReturn(Optional.of(share));
        HealthDocument lab = document("lab-1", "Xét nghiệm");
        HealthDocument prescription = document("prescription-1", "Đơn thuốc");
        when(documents.findByOwnerOrderByCreatedAtDesc(share.owner)).thenReturn(List.of(lab, prescription));

        AuditService audit = mock(AuditService.class);
        controller = new HealthFeaturesController(
                profiles, documents, reminders, contributions, shares, crypto, audit, json,
                mock(DeviceIdentityService.class));

        List<java.util.Map<String, Object>> visible = controller.sharedDocuments(authentication(share.doctor),
                "share-1",
                mock(jakarta.servlet.http.HttpServletRequest.class));

        assertEquals(1, visible.size());
        assertEquals("lab-1", visible.get(0).get("id"));
        verify(audit).append(eq(share.doctor), eq(share.owner), eq("SHARED_DOCUMENTS_LIST"), eq("share-1"), any());
    }

    @Test
    void taiLieuScopeDoesNotOpenOtherDocumentTypesOrMatchByTitle() {
        ShareSession share = activeShare(List.of("Tài liệu"));
        when(shares.findById("share-1")).thenReturn(Optional.of(share));
        HealthDocument generalDoc = document("doc-1", "Tài liệu");
        HealthDocument labNamedTaiLieu = new HealthDocument("lab-1", "patient@example.test", "Tài liệu", "Xét nghiệm",
                "image/jpeg", "lab.jpg", "2026-03-20", "Clinic", "Diagnosis", "encrypted-content", Instant.now());
        when(documents.findByOwnerOrderByCreatedAtDesc(share.owner)).thenReturn(List.of(generalDoc, labNamedTaiLieu));

        List<java.util.Map<String, Object>> visible = controller.sharedDocuments(authentication(share.doctor),
                "share-1",
                mock(jakarta.servlet.http.HttpServletRequest.class));

        assertEquals(1, visible.size());
        assertEquals("doc-1", visible.get(0).get("id"));
    }

    @Test
    void doctorCannotSubmitWhenPatientDidNotGrantWritePermission() {
        ShareSession share = activeShare(List.of("Đơn thuốc"));
        share.allowDoctorNotes = false;
        when(shares.findById("share-1")).thenReturn(Optional.of(share));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.createContribution(authentication(share.doctor), "share-1",
                        new HealthFeaturesController.ContributionInput("PRESCRIPTION", "Prescription", "Details")));

        assertEquals(403, error.getStatusCode().value());
        verify(contributions, never()).save(any(DoctorContribution.class));
    }

    @Test
    void submittedContributionRemainsPendingUntilThePatientApprovesIt() {
        ShareSession share = activeShare(List.of("Đơn thuốc"));
        share.allowDoctorNotes = true;
        when(shares.findById("share-1")).thenReturn(Optional.of(share));
        when(contributions.save(any(DoctorContribution.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var submitted = controller.createContribution(authentication(share.doctor), "share-1",
                new HealthFeaturesController.ContributionInput("PRESCRIPTION", "Prescription", "Take once daily"));
        var saved = org.mockito.ArgumentCaptor.forClass(DoctorContribution.class);
        verify(contributions).save(saved.capture());
        assertEquals("PENDING", submitted.get("status"));
        assertFalse(saved.getValue().encryptedPayload.contains("Take once daily"));

        when(contributions.findById(saved.getValue().id)).thenReturn(Optional.of(saved.getValue()));
        var approved = controller.approveContribution(authentication(share.owner), saved.getValue().id);
        assertEquals("APPROVED", approved.get("status"));

        HealthRecordRepository records = mock(HealthRecordRepository.class);
        when(records.findByOwnerOrderByCreatedAtDesc(share.owner)).thenReturn(List.of());
        when(contributions.findByOwnerOrderByCreatedAtDesc(share.owner)).thenReturn(List.of(saved.getValue()));
        ApiController api = new ApiController(records, shares, contributions, crypto, mock(AuditService.class),
                json, mock(AccountRepository.class), mock(SecurityAlertService.class), mock(FcmPushService.class),
                mock(DeviceIdentityService.class));
        var healthRecords = api.myRecords(authentication(share.owner));
        assertEquals(1, healthRecords.size());
        assertEquals("Đơn thuốc", healthRecords.get(0).get("type"));
    }

    private ShareSession activeShare(List<String> scope) {
        ShareSession share = new ShareSession();
        share.id = "share-1";
        share.owner = "patient@example.test";
        share.doctor = "doctor@example.test";
        share.approved = true;
        share.revoked = false;
        share.expiresAt = Instant.now().plusSeconds(600);
        try {
            share.encryptedScope = crypto.encrypt(json.writeValueAsString(scope));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        return share;
    }

    private HealthDocument document(String id, String type) {
        return new HealthDocument(id, "patient@example.test", "Document", type, "image/jpeg",
                id + ".jpg", "2026-03-20", "Clinic", "Diagnosis", "encrypted-content", Instant.now());
    }

    private Authentication authentication(String name) {
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn(name);
        return authentication;
    }
}
