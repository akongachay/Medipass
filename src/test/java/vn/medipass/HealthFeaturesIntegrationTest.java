package vn.medipass;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.datasource.url=jdbc:h2:mem:account-lifecycle-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.mail.host=localhost",
        "medipass.crypto-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "medipass.audit-key=integration-test-only-audit-key-change-me",
        "medipass.bootstrap-admin-email=admin-integration@example.test",
        "medipass.bootstrap-admin-password=StrongAdminPassword123"
})
@AutoConfigureMockMvc
class HealthFeaturesIntegrationTest {
    private static final String PATIENT_EMAIL = "health-features-patient@example.test";
    private static final String DOCTOR_EMAIL = "health-features-doctor@example.test";
    private static final String PASSWORD = "StrongHealthPassword123";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AccountRepository accounts;
    @Autowired
    PasswordEncoder passwords;
    @Autowired
    HealthDocumentRepository documents;
    @Autowired
    PatientProfileRepository profiles;
    @Autowired
    HealthReminderRepository reminders;
    @Autowired
    HealthAppointmentRepository appointments;
    @Autowired
    ShareSessionRepository shares;
    @Autowired
    HealthRecordRepository records;
    @Autowired
    AuditEventRepository auditEvents;
    @Autowired
    AuditService audit;
    @Autowired
    SecurityAlertService securityAlerts;
    @Autowired
    PrivacyConsentLedger consentLedger;
    @Autowired
    TrustedDeviceRepository trustedDevices;
    @Autowired
    SecurityAlertRepository securityAlertsRepo;
    @Autowired
    DoctorContributionRepository contributions;
    @Autowired
    CryptoService crypto;
    @MockBean
    JavaMailSender mailSender;

    @Test
    void healthDataSyncAndDoctorReviewAreBoundToTheApprovedShare() throws Exception {
        createAccount(PATIENT_EMAIL, AccountRole.PATIENT);
        createAccount(DOCTOR_EMAIL, AccountRole.DOCTOR);
        Csrf patientCsrf = csrf();
        MockHttpSession patientSession = login(PATIENT_EMAIL, patientCsrf);

        mvc.perform(put("/api/profile")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "bloodType", "A+",
                        "allergies", "Peanuts",
                        "chronicConditions", "Asthma",
                        "currentMedications", "Inhaler",
                        "emergencyContactName", "Contact",
                        "emergencyContactPhone", "0900000000"))))
                .andExpect(status().isOk());
        PatientProfile profile = profiles.findById(PATIENT_EMAIL).orElseThrow();
        assertFalse(profile.encryptedPayload.contains("Peanuts"));

        Csrf doctorCsrf = csrf();
        MockHttpSession doctorSession = login(DOCTOR_EMAIL, doctorCsrf);
        byte[] image = { (byte) 0xff, (byte) 0xd8, (byte) 0xff, 1, 2, 3 };
        byte[] expectedImage = image.clone();
        String documentId = UUID.randomUUID().toString();
        MockMultipartFile photo = new MockMultipartFile("file", "test.jpg", "image/jpeg", image);
        mvc.perform(multipart("/api/documents")
                .file(photo)
                .param("title", "Lab report")
                .param("type", "Xét nghiệm")
                .param("clientId", documentId)
                .param("visitDate", "2026-03-20")
                .param("facilityName", "Clinic")
                .param("diagnosis", "Routine follow-up")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk());
        HealthDocument storedDocument = documents.findById(documentId).orElseThrow();
        assertFalse(
                storedDocument.encryptedContent.contains(java.util.Base64.getEncoder().encodeToString(expectedImage)));
        assertEquals("2026-03-20", storedDocument.visitDate);
        assertEquals("Clinic", storedDocument.facilityName);
        assertEquals("Routine follow-up", storedDocument.diagnosis);

        ShareSession share = createApprovedShare(documentId);
        MvcResult sharedDocuments = mvc.perform(get("/api/shares/{id}/documents", share.id)
                .session(doctorSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode documentList = json.readTree(sharedDocuments.getResponse().getContentAsByteArray());
        assertEquals(1, documentList.size());
        mvc.perform(get("/api/shares/{shareId}/documents/{documentId}/content", share.id, documentId)
                .session(doctorSession))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .bytes(expectedImage));
        mvc.perform(get("/api/shares/{id}/profile", share.id).session(doctorSession))
                .andExpect(status().isOk());
        mvc.perform(get("/api/documents").session(doctorSession))
                .andExpect(status().isForbidden());

        share = shares.findById(share.id).orElseThrow();
        share.encryptedScope = crypto.encrypt(json.writeValueAsString(List.of("Hồ sơ tóm tắt")));
        shares.save(share);
        mvc.perform(get("/api/shares/{shareId}/documents/{documentId}/content", share.id, documentId)
                .session(doctorSession))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/shares/{shareId}/contributions", share.id)
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "type", "PRESCRIPTION",
                        "title", "New prescription",
                        "content", "Take once daily"))))
                .andExpect(status().isOk());
        MvcResult pending = mvc.perform(get("/api/contributions").session(patientSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode pendingItems = json.readTree(pending.getResponse().getContentAsByteArray());
        String contributionId = pendingItems.get(0).get("id").asText();
        assertEquals("PENDING", pendingItems.get(0).get("status").asText());

        mvc.perform(post("/api/contributions/{id}/approve", contributionId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk());
        MvcResult healthRecords = mvc.perform(get("/api/records").session(patientSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode approvedRecords = json.readTree(healthRecords.getResponse().getContentAsByteArray());
        assertEquals("Đơn thuốc", approvedRecords.get(0).get("type").asText());

        share = shares.findById(share.id).orElseThrow();
        share.allowDoctorNotes = false;
        shares.save(share);
        mvc.perform(post("/api/shares/{shareId}/contributions", share.id)
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "type", "NOTE",
                        "title", "Expired scope",
                        "content", "Should not be accepted"))))
                .andExpect(status().isForbidden());

        HealthFeaturesController.ReminderInput reminderInput = new HealthFeaturesController.ReminderInput(
                "MEDICATION", "Private medication", "Dose details",
                Instant.now().plusSeconds(3600), false);
        mvc.perform(post("/api/reminders")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(reminderInput)))
                .andExpect(status().isOk());
        assertFalse(reminders.findByOwnerOrderByDueAtAsc(PATIENT_EMAIL).get(0).encryptedPayload
                .contains("Private medication"));
    }

    @Test
    void patientCanReadSyncedImagesUpdateRecordsAndStoreStructuredHealthData() throws Exception {
        String email = "structured-health-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(email, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        Csrf csrf = csrf();
        MockHttpSession session = login(email, csrf);

        byte[] image = { (byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x01 };
        byte[] expectedImage = image.clone();
        String documentId = UUID.randomUUID().toString();
        mvc.perform(multipart("/api/documents")
                .file(new MockMultipartFile("file", "scan.jpg", "image/jpeg", image))
                .param("title", "Kết quả khám")
                .param("type", "Xét nghiệm")
                .param("clientId", documentId)
                .param("visitDate", "2026-12-14")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/documents/{id}/content", documentId).session(session))
                .andExpect(status().isOk())
                .andExpect(result -> assertArrayEquals(expectedImage, result.getResponse().getContentAsByteArray()));

        MvcResult createdRecord = mvc.perform(post("/api/records")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Lần khám",
                        "type", "Lần khám",
                        "date", "2026-12-14",
                        "place", "Phòng khám A",
                        "diagnosis", "Khám ban đầu"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode record = json.readTree(createdRecord.getResponse().getContentAsByteArray());
        String recordId = record.path("id").asText();
        long version = record.path("version").asLong();
        MvcResult updatedRecord = mvc.perform(put("/api/records/{id}", recordId)
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Lần khám đã sửa",
                        "type", "Lần khám",
                        "date", "2026-12-14",
                        "place", "Phòng khám B",
                        "diagnosis", "Đã cập nhật",
                        "version", version))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode updatedJson = json.readTree(updatedRecord.getResponse().getContentAsByteArray());
        assertEquals("Lần khám đã sửa", updatedJson.path("title").asText());
        assertTrue(updatedJson.path("version").asLong() > version);
        mvc.perform(put("/api/records/{id}", recordId)
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Ghi đè cũ",
                        "type", "Lần khám",
                        "date", "2026-12-14",
                        "place", "Phòng khám B",
                        "diagnosis", "",
                        "version", version))))
                .andExpect(status().isConflict());

        MvcResult prescriptionResponse = mvc.perform(post("/api/prescriptions")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Đơn thuốc",
                        "date", "2026-12-14",
                        "place", "Phòng khám B",
                        "diagnosis", "Viêm họng",
                        "prescriber", "Bác sĩ A",
                        "medications", List.of(Map.of(
                                "name", "Thuốc A",
                                "activeIngredient", "Hoạt chất A",
                                "strength", "500 mg",
                                "form", "Viên",
                                "doseAmount", 1,
                                "doseUnit", "viên",
                                "timesPerDay", 2,
                                "durationDays", 5,
                                "instructions", "Sau ăn"))))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode prescription = json.readTree(prescriptionResponse.getResponse().getContentAsByteArray());
        assertEquals("Thuốc A", prescription.path("medications").get(0).path("name").asText());
        HealthRecord prescriptionRecord = records.findById(prescription.path("id").asText()).orElseThrow();
        assertFalse(prescriptionRecord.encryptedPayload.contains("Thuốc A"));

        MvcResult labResponse = mvc.perform(post("/api/lab-results")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Xét nghiệm máu",
                        "sampleDate", "2026-12-14",
                        "facilityName", "MedLab",
                        "testName", "Glucose",
                        "value", 11.2,
                        "unit", "mmol/L",
                        "referenceLow", 4.0,
                        "referenceHigh", 10.0))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode lab = json.readTree(labResponse.getResponse().getContentAsByteArray());
        assertEquals("HIGH", lab.path("labResult").path("flag").asText());
    }

    @Test
    void medicationScheduleCreatesDoseLogsAndAppointmentsCanBeManaged() throws Exception {
        String email = "schedule-health-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(email, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        Csrf csrf = csrf();
        MockHttpSession session = login(email, csrf);
        java.time.LocalDate start = java.time.LocalDate.now().plusDays(1);
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        Instant firstDose = start.atTime(8, 0).atZone(zone).toInstant();

        mvc.perform(post("/api/reminders")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "type", "MEDICATION",
                        "title", "Private medicine",
                        "details", "One tablet",
                        "dueAt", firstDose.toString(),
                        "repeatDaily", true,
                        "times", List.of("08:00", "20:00"),
                        "daysOfWeek", List.of(start.getDayOfWeek().getValue()),
                        "startDate", start.toString(),
                        "endDate", start.toString(),
                        "timeZone", zone.getId()))))
                .andExpect(status().isOk());

        MvcResult logsResponse = mvc.perform(get("/api/dose-logs")
                .param("date", start.toString())
                .session(session))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode doseLogs = json.readTree(logsResponse.getResponse().getContentAsByteArray());
        assertEquals(2, doseLogs.size());
        String doseLogId = doseLogs.get(0).path("id").asText();
        assertEquals("PENDING", doseLogs.get(0).path("status").asText());
        MvcResult takenResponse = mvc.perform(post("/api/dose-logs/{id}/taken", doseLogId)
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("TAKEN", json.readTree(takenResponse.getResponse().getContentAsByteArray())
                .path("status").asText());

        Instant appointmentAt = Instant.now().plusSeconds(3 * 24 * 3600L);
        MvcResult appointmentResponse = mvc.perform(post("/api/appointments")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Tái khám",
                        "startsAt", appointmentAt.toString(),
                        "facilityName", "MedLab",
                        "doctorName", "Bác sĩ B",
                        "department", "Nội khoa",
                        "purpose", "Theo dõi",
                        "preparation", "Nhịn ăn 8 giờ"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode appointment = json.readTree(appointmentResponse.getResponse().getContentAsByteArray());
        String appointmentId = appointment.path("id").asText();
        HealthAppointment storedAppointment = appointments.findById(appointmentId).orElseThrow();
        assertFalse(storedAppointment.encryptedPayload.contains("MedLab"));
        mvc.perform(put("/api/appointments/{id}/status", appointmentId)
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("status", "ATTENDED"))))
                .andExpect(status().isOk());
        assertEquals("ATTENDED", appointments.findById(appointmentId).orElseThrow().status);
    }

    @Test
    void exportIncludesPatientDataAndConsentWithdrawalCanBeReversed() throws Exception {
        String email = "privacy-export-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(email, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        consentLedger.accept(email);

        String recordId = UUID.randomUUID().toString();
        records.save(new HealthRecord(recordId, email,
                crypto.encrypt(json.writeValueAsString(Map.of("title", "Visit", "diagnosis", "Migraine"))),
                Instant.now()));
        profiles.save(new PatientProfile(email,
                crypto.encrypt(json.writeValueAsString(Map.of("bloodType", "O+"))), Instant.now()));
        byte[] image = { 1, 2, 3, 4 };
        String documentId = UUID.randomUUID().toString();
        documents.save(new HealthDocument(documentId, email, "Scan", "Imaging", "image/jpeg", "scan.jpg",
                "2026-03-20", "Clinic", "Test diagnosis",
                crypto.encrypt(Base64.getEncoder().encodeToString(image)), Instant.now()));
        ShareSession share = createOwnedShare(email);

        Csrf csrf = csrf();
        MockHttpSession session = login(email, csrf);
        MvcResult exported = mvc.perform(get("/api/account/export").session(session))
                .andExpect(status().isOk())
                .andReturn();
        if (exported.getRequest().isAsyncStarted()) {
            exported = mvc.perform(asyncDispatch(exported)).andExpect(status().isOk()).andReturn();
        }
        assertEquals("application/zip", exported.getResponse().getContentType());
        assertTrue(exported.getResponse().getHeader("Cache-Control").contains("no-store"));

        String manifest = null;
        byte[] documentBytes = null;
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(exported.getResponse().getContentAsByteArray()))) {
            var entry = zip.getNextEntry();
            while (entry != null) {
                ByteArrayOutputStream contents = new ByteArrayOutputStream();
                zip.transferTo(contents);
                if ("manifest.json".equals(entry.getName())) {
                    manifest = contents.toString(java.nio.charset.StandardCharsets.UTF_8);
                } else if (entry.getName().startsWith("documents/")) {
                    documentBytes = contents.toByteArray();
                }
                zip.closeEntry();
                entry = zip.getNextEntry();
            }
        }
        assertNotNull(manifest);
        assertTrue(manifest.contains("Migraine"));
        assertTrue(manifest.contains("bloodType"));
        assertTrue(manifest.contains("accessLog"));
        assertTrue(manifest.contains("policyVersion"));
        assertTrue(manifest.contains("MediPass xử lý thông tin tài khoản"));
        assertArrayEquals(image, documentBytes);

        mvc.perform(post("/api/account/consent/withdraw")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk());
        assertTrue(shares.findById(share.id).orElseThrow().revoked);
        mvc.perform(get("/api/records").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/account/export").session(session)).andExpect(status().isOk());

        mvc.perform(post("/api/account/consent/accept")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/records").session(session)).andExpect(status().isOk());
    }

    @Test
    void permanentDeletionRemovesOwnedDataAnonymizesAlertsAndKeepsAuditValid() throws Exception {
        String email = "privacy-delete-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(email, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        records.save(new HealthRecord(UUID.randomUUID().toString(), email,
                crypto.encrypt("{\"title\":\"Private\"}"), Instant.now()));
        profiles.save(new PatientProfile(email, crypto.encrypt("{}"), Instant.now()));
        securityAlerts.record("TEST_EVENT", "LOW", email, "test alert");
        audit.append(email, email, "TEST_EVENT", "test resource");

        Csrf csrf = csrf();
        MockHttpSession session = login(email, csrf);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/account")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isNoContent());

        assertFalse(accounts.findByEmailIgnoreCase(email).isPresent());
        assertTrue(records.findByOwnerOrderByCreatedAtDesc(email).isEmpty());
        assertFalse(profiles.findById(email).isPresent());
        assertTrue(audit.listForOwner(email).isEmpty());
        assertEquals("deleted account", securityAlerts.list().stream()
                .filter(alert -> "TEST_EVENT".equals(alert.get("category")))
                .findFirst().orElseThrow().get("source"));
        String auditState = auditEvents.findAllByOrderBySequenceAsc().stream()
                .map(event -> event.sequence + ":" + event.actor + ":" + event.previousMac + ":" + event.mac)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertEquals(Boolean.TRUE, audit.verify().get("valid"), audit.verify() + "\n" + auditState);
        assertTrue(auditEvents.count() >= 2);
        assertFalse(auditEvents.findAllByOrderBySequenceAsc().stream()
                .anyMatch(event -> email.equals(event.actor) || email.equals(event.subjectOwner)));
    }

    @Test
    void securityAlertsAreAdminOnlyAndCanBeAcknowledged() throws Exception {
        String patientEmail = "alert-patient-" + UUID.randomUUID() + "@example.test";
        String doctorEmail = "alert-doctor-" + UUID.randomUUID() + "@example.test";
        String adminEmail = "alert-admin-" + UUID.randomUUID() + "@example.test";
        createAccount(patientEmail, AccountRole.PATIENT);
        createAccount(doctorEmail, AccountRole.DOCTOR);
        createAccount(adminEmail, AccountRole.ADMIN);

        Csrf patientCsrf = csrf();
        MockHttpSession patientSession = login(patientEmail, patientCsrf);
        mvc.perform(get("/api/admin/security-alerts").session(patientSession))
                .andExpect(status().isForbidden());

        Csrf doctorCsrf = csrf();
        MockHttpSession doctorSession = login(doctorEmail, doctorCsrf);
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/shares/scan")
                    .session(doctorSession)
                    .cookie(doctorCsrf.cookie())
                    .header("X-XSRF-TOKEN", doctorCsrf.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(Map.of("token", "invalid-" + i))))
                    .andExpect(status().isNotFound());
        }

        Csrf adminCsrf = csrf();
        MockHttpSession adminSession = login(adminEmail, adminCsrf);
        MvcResult response = mvc.perform(get("/api/admin/security-alerts").session(adminSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode alerts = json.readTree(response.getResponse().getContentAsByteArray());
        JsonNode alert = null;
        for (JsonNode candidate : alerts) {
            if ("QR_INVALID".equals(candidate.path("category").asText())
                    && doctorEmail.equals(candidate.path("source").asText())) {
                alert = candidate;
                break;
            }
        }
        assertNotNull(alert);
        assertEquals(2, alert.path("occurrences").asInt());
        long alertId = alert.path("id").asLong();
        mvc.perform(post("/api/admin/security-alerts/{id}/acknowledge", alertId)
                .session(adminSession)
                .cookie(adminCsrf.cookie())
                .header("X-XSRF-TOKEN", adminCsrf.token()))
                .andExpect(status().isOk());
        assertTrue(securityAlerts.list().stream()
                .filter(item -> alertId == ((Number) item.get("id")).longValue())
                .findFirst().orElseThrow().get("acknowledged").equals(Boolean.TRUE));
    }

    @Test
    void doctorFacilityAndPatientRecordDetailsAreReturnedByTheApi() throws Exception {
        String patientEmail = "details-patient-" + UUID.randomUUID() + "@example.test";
        String doctorEmail = "details-doctor-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(patientEmail, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        Account doctor = createAccount(doctorEmail, AccountRole.DOCTOR);
        doctor.fullName = "Dr. Example";
        doctor.facilityName = "Central Clinic";
        accounts.save(doctor);

        Csrf patientCsrf = csrf();
        MockHttpSession patientSession = login(patientEmail, patientCsrf);
        MvcResult createdShare = mvc.perform(post("/api/shares")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "scopes", List.of("Hồ sơ tóm tắt"),
                        "durationMinutes", 15,
                        "allowDoctorNotes", false))))
                .andExpect(status().isOk())
                .andReturn();
        String token = json.readTree(createdShare.getResponse().getContentAsByteArray()).path("token").asText();

        Csrf doctorCsrf = csrf();
        MockHttpSession doctorSession = login(doctorEmail, doctorCsrf);
        MvcResult scanned = mvc.perform(post("/api/shares/scan")
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("token", token))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode scanResult = json.readTree(scanned.getResponse().getContentAsByteArray());
        assertEquals("Dr. Example", scanResult.path("doctorName").asText());
        assertEquals("Central Clinic", scanResult.path("doctorFacility").asText());

        MvcResult patientShares = mvc.perform(get("/api/shares").session(patientSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode shareView = json.readTree(patientShares.getResponse().getContentAsByteArray()).get(0);
        assertEquals("Dr. Example", shareView.path("doctorName").asText());
        assertEquals("Central Clinic", shareView.path("doctorFacility").asText());

        mvc.perform(post("/api/records")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Annual checkup",
                        "type", "Khám tổng quát",
                        "date", "2026-03-20",
                        "place", "Central Clinic",
                        "diagnosis", "No concerns"))))
                .andExpect(status().isOk());
        JsonNode record = json.readTree(mvc.perform(get("/api/records").session(patientSession))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).get(0);
        assertEquals("2026-03-20", record.path("date").asText());
        assertEquals("Central Clinic", record.path("place").asText());
        assertEquals("No concerns", record.path("diagnosis").asText());
    }

    @Test
    void keystoreDeviceProofIsRequiredForDeviceSignalsAndRootReportsCreateAlerts() throws Exception {
        String email = "trusted-device-" + UUID.randomUUID() + "@example.test";
        createAccount(email, AccountRole.PATIENT);
        Csrf csrf = csrf();
        MockHttpSession session = login(email, csrf);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair keyPair = generator.generateKeyPair();
        String deviceId = UUID.randomUUID().toString();
        String publicKey = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());

        mvc.perform(post("/api/devices/register")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "deviceId", deviceId,
                        "label", "Test Android",
                        "publicKey", publicKey))))
                .andExpect(status().isOk());

        String timestamp = Long.toString(System.currentTimeMillis());
        String payload = "POST|/api/devices/signals|" + timestamp + "|" + deviceId;
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signed = Base64.getEncoder().encodeToString(signer.sign());

        mvc.perform(post("/api/devices/signals")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .header("X-MediPass-Device-ID", deviceId)
                .header("X-MediPass-Device-Time", timestamp)
                .header("X-MediPass-Device-Signature", signed)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("rootIndicators", true, "emulator", false))))
                .andExpect(status().isOk());

        TrustedDevice device = trustedDevices.findByOwnerAndId(email, deviceId).orElseThrow();
        assertEquals("Test Android", device.label);
        assertTrue(securityAlerts.list().stream().anyMatch(
                alert -> "ROOT_INDICATORS".equals(alert.get("category")) && email.equals(alert.get("source"))));

        mvc.perform(post("/api/devices/signals")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .header("X-MediPass-Device-ID", deviceId)
                .header("X-MediPass-Device-Time", timestamp)
                .header("X-MediPass-Device-Signature", "invalid")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("rootIndicators", false, "emulator", false))))
                .andExpect(status().isForbidden());

        String overflowTimestamp = Long.toString(Long.MIN_VALUE + System.currentTimeMillis());
        signer.initSign(keyPair.getPrivate());
        signer.update(("POST|/api/devices/signals|" + overflowTimestamp + "|" + deviceId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String overflowSignature = Base64.getEncoder().encodeToString(signer.sign());
        mvc.perform(post("/api/devices/signals")
                .session(session)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token())
                .header("X-MediPass-Device-ID", deviceId)
                .header("X-MediPass-Device-Time", overflowTimestamp)
                .header("X-MediPass-Device-Signature", overflowSignature)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("rootIndicators", false, "emulator", false))))
                .andExpect(status().isForbidden());
        assertTrue(securityAlerts.list().stream()
                .anyMatch(alert -> "DEVICE_SIGNATURE_INVALID".equals(alert.get("category"))
                        && email.equals(alert.get("source"))));
    }

    @Test
    void controlledQrSharingLifecycleFilteringExtensionAndRevocationCascadeWorkEndToEnd() throws Exception {
        String patientEmail = "qr-patient-" + UUID.randomUUID() + "@example.test";
        String doctorEmail = "qr-doctor-" + UUID.randomUUID() + "@example.test";
        String adminEmail = "qr-admin-" + UUID.randomUUID() + "@example.test";
        Account patient = createAccount(patientEmail, AccountRole.PATIENT);
        patient.consentGivenAt = Instant.now();
        accounts.save(patient);
        Account doctor = createAccount(doctorEmail, AccountRole.DOCTOR);
        doctor.fullName = "BS. Nguyễn Minh";
        doctor.facilityName = "Bệnh viện Trung ương";
        accounts.save(doctor);
        createAccount(adminEmail, AccountRole.ADMIN);

        Csrf patientCsrf = csrf();
        MockHttpSession patientSession = login(patientEmail, patientCsrf);
        Csrf doctorCsrf = csrf();
        MockHttpSession doctorSession = login(doctorEmail, doctorCsrf);

        // /s share portal endpoint resolves to index.html
        mvc.perform(get("/s")).andExpect(status().isOk());

        // Reject non-allowlisted scopes
        mvc.perform(post("/api/shares")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "scopes", List.of("Tất cả hồ sơ"),
                        "durationMinutes", 30))))
                .andExpect(status().isBadRequest());

        // Create two records (one recent, one older than 6 months) and two documents
        MvcResult rec1Res = mvc.perform(post("/api/records")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Đơn thuốc mới",
                        "type", "Đơn thuốc",
                        "date", java.time.LocalDate.now().toString(),
                        "place", "Phòng khám A",
                        "diagnosis", "Viêm họng"))))
                .andExpect(status().isOk())
                .andReturn();
        String rec1Id = json.readTree(rec1Res.getResponse().getContentAsByteArray()).path("id").asText();

        mvc.perform(post("/api/records")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "title", "Đơn thuốc cũ",
                        "type", "Đơn thuốc",
                        "date", java.time.LocalDate.now().minusMonths(9).toString(),
                        "place", "Phòng khám A",
                        "diagnosis", "Cảm cúm"))))
                .andExpect(status().isOk());

        // Create QR with custom TTL (2 min), maxViews=1, lookback=3 months, specific
        // record selection
        MvcResult shareCreated = mvc.perform(post("/api/shares")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "scopes", List.of("Đơn thuốc"),
                        "durationMinutes", 15,
                        "allowDoctorNotes", true,
                        "qrTtlMinutes", 2,
                        "maxViews", 1,
                        "lookbackMonths", 3,
                        "selectedRecordIds", List.of(rec1Id)))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode createdNode = json.readTree(shareCreated.getResponse().getContentAsByteArray());
        String shareId = createdNode.path("id").asText();
        String firstUrl = createdNode.path("shareUrl").asText();
        assertTrue(firstUrl.contains("/s#"));
        assertEquals("AWAITING_SCAN", createdNode.path("status").asText());

        // Simulate expired QR -> scan returns 410, regenerate-qr issues a fresh valid
        // QR
        ShareSession expiredQr = shares.findById(shareId).orElseThrow();
        expiredQr.qrExpiresAt = Instant.now().minusSeconds(5);
        shares.save(expiredQr);
        mvc.perform(post("/api/shares/scan")
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("token", firstUrl))))
                .andExpect(status().isGone());

        MvcResult regenRes = mvc.perform(post("/api/shares/{id}/regenerate-qr", shareId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk())
                .andReturn();
        String regeneratedUrl = json.readTree(regenRes.getResponse().getContentAsByteArray()).path("shareUrl").asText();

        // Doctor scans regenerated QR URL -> gets 6-digit verificationCode and 10-min
        // approval window
        MvcResult scanRes = mvc.perform(post("/api/shares/scan")
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("token", regeneratedUrl))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode scanJson = json.readTree(scanRes.getResponse().getContentAsByteArray());
        String verificationCode = scanJson.path("verificationCode").asText();
        assertEquals(6, verificationCode.length());
        assertEquals("PENDING_APPROVAL", scanJson.path("status").asText());

        // Replay of the same QR token is rejected
        mvc.perform(post("/api/shares/scan")
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("token", regeneratedUrl))))
                .andExpect(status().isGone());

        // Patient sees matching verificationCode before approving
        JsonNode patientShareBefore = json.readTree(mvc.perform(get("/api/shares").session(patientSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get(0);
        assertEquals(verificationCode, patientShareBefore.path("verificationCode").asText());

        // Pending approval expires after 10 minutes
        ShareSession pendingShare = shares.findById(shareId).orElseThrow();
        Instant originalApprovalExpiry = pendingShare.approvalExpiresAt;
        pendingShare.approvalExpiresAt = Instant.now().minusSeconds(1);
        shares.save(pendingShare);
        mvc.perform(post("/api/shares/{id}/approve", shareId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isConflict());

        // Restore valid approval window and approve -> duration starts from approval
        // time
        pendingShare = shares.findById(shareId).orElseThrow();
        pendingShare.approvalExpiresAt = originalApprovalExpiry;
        shares.save(pendingShare);
        Instant beforeApprove = Instant.now();
        MvcResult approvedRes = mvc.perform(post("/api/shares/{id}/approve", shareId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode approvedJson = json.readTree(approvedRes.getResponse().getContentAsByteArray());
        assertEquals("ACTIVE", approvedJson.path("status").asText());
        assertTrue(approvedJson.path("verificationCode").isMissingNode());
        Instant expiresAt = Instant.parse(approvedJson.path("expiresAt").asText());
        assertTrue(expiresAt.isAfter(beforeApprove.plusSeconds(14 * 60)));

        // Doctor requests +15 min extension and patient approves
        mvc.perform(post("/api/shares/{id}/extension-request", shareId)
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("minutes", 15))))
                .andExpect(status().isOk());
        MvcResult extApproved = mvc.perform(post("/api/shares/{id}/extension/approve", shareId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk())
                .andReturn();
        Instant extendedExpiry = Instant.parse(json.readTree(extApproved.getResponse().getContentAsByteArray())
                .path("expiresAt").asText());
        assertTrue(extendedExpiry.isAfter(expiresAt.plusSeconds(14 * 60)));

        // Doctor submits a pending contribution, then opens shared bundle once
        // (maxViews = 1)
        MvcResult contribRes = mvc.perform(post("/api/shares/{shareId}/contributions", shareId)
                .session(doctorSession)
                .cookie(doctorCsrf.cookie())
                .header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "type", "NOTE",
                        "title", "Lưu ý khám",
                        "content", "Uống đủ nước"))))
                .andExpect(status().isOk())
                .andReturn();
        String contribId = json.readTree(contribRes.getResponse().getContentAsByteArray()).path("id").asText();

        MvcResult bundleRes = mvc.perform(get("/api/shares/{id}/bundle", shareId).session(doctorSession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode bundleJson = json.readTree(bundleRes.getResponse().getContentAsByteArray());
        assertEquals(1, bundleJson.path("records").size());
        assertEquals(rec1Id, bundleJson.path("records").get(0).path("id").asText());

        // Second open exceeds maxViews=1
        mvc.perform(get("/api/shares/{id}/bundle", shareId).session(doctorSession))
                .andExpect(status().isForbidden());

        // Revoke cancels pending contributions from this share
        mvc.perform(post("/api/shares/{id}/revoke", shareId)
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("reason", "Đã khám xong"))))
                .andExpect(status().isOk());
        ShareSession revokedShare = shares.findById(shareId).orElseThrow();
        assertEquals(ShareStatus.REVOKED, revokedShare.status);
        assertEquals("Đã khám xong", revokedShare.decisionReason);
        assertEquals("CANCELLED", contributions.findById(contribId).orElseThrow().status);

        // Deny sets DENIED (distinct from REVOKED); revoke-all and doctor suspension
        // revoke active shares
        MvcResult share2Res = mvc.perform(post("/api/shares")
                .session(patientSession)
                .cookie(patientCsrf.cookie())
                .header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("scopes", List.of("Ghi chú"), "durationMinutes", 30))))
                .andExpect(status().isOk()).andReturn();
        String share2Id = json.readTree(share2Res.getResponse().getContentAsByteArray()).path("id").asText();
        String share2Token = json.readTree(share2Res.getResponse().getContentAsByteArray()).path("token").asText();
        mvc.perform(post("/api/shares/scan")
                .session(doctorSession).cookie(doctorCsrf.cookie()).header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("token", share2Token))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/shares/{id}/deny", share2Id)
                .session(patientSession).cookie(patientCsrf.cookie()).header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("reason", "Nhầm bác sĩ"))))
                .andExpect(status().isOk());
        assertEquals(ShareStatus.DENIED, shares.findById(share2Id).orElseThrow().status);
        assertFalse(shares.findById(share2Id).orElseThrow().revoked);

        // Create and approve share3, then suspend doctor -> share3 auto-revoked
        MvcResult share3Res = mvc.perform(post("/api/shares")
                .session(patientSession).cookie(patientCsrf.cookie()).header("X-XSRF-TOKEN", patientCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("scopes", List.of("Ghi chú"), "durationMinutes", 30))))
                .andExpect(status().isOk()).andReturn();
        String share3Id = json.readTree(share3Res.getResponse().getContentAsByteArray()).path("id").asText();
        String share3Token = json.readTree(share3Res.getResponse().getContentAsByteArray()).path("token").asText();
        mvc.perform(post("/api/shares/scan")
                .session(doctorSession).cookie(doctorCsrf.cookie()).header("X-XSRF-TOKEN", doctorCsrf.token())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("token", share3Token))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/shares/{id}/approve", share3Id)
                .session(patientSession).cookie(patientCsrf.cookie()).header("X-XSRF-TOKEN", patientCsrf.token()))
                .andExpect(status().isOk());

        Csrf adminCsrf = csrf();
        MockHttpSession adminSession = login(adminEmail, adminCsrf);
        mvc.perform(post("/api/admin/accounts/{id}/suspend", doctor.id)
                .session(adminSession).cookie(adminCsrf.cookie()).header("X-XSRF-TOKEN", adminCsrf.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("reason", "Tạm khóa kiểm tra"))))
                .andExpect(status().isOk());
        assertEquals(ShareStatus.REVOKED, shares.findById(share3Id).orElseThrow().status);
    }

    private Account createAccount(String email, AccountRole role) {
        Account account = new Account();
        account.email = email;
        account.passwordHash = passwords.encode(PASSWORD);
        account.fullName = role.name();
        account.role = role;
        account.status = AccountStatus.ACTIVE;
        account.createdAt = Instant.now();
        account.updatedAt = account.createdAt;
        return accounts.save(account);
    }

    private ShareSession createOwnedShare(String owner) throws Exception {
        ShareSession share = new ShareSession();
        share.id = UUID.randomUUID().toString();
        share.owner = owner;
        share.tokenHash = crypto.sha256(share.id);
        share.encryptedScope = crypto.encrypt(json.writeValueAsString(List.of("Hồ sơ tóm tắt")));
        share.expiresAt = Instant.now().plusSeconds(600);
        share.qrExpiresAt = share.expiresAt;
        share.consumed = false;
        share.requested = false;
        share.approved = false;
        share.revoked = false;
        share.allowDoctorNotes = false;
        share.createdAt = Instant.now();
        return shares.save(share);
    }

    private ShareSession createApprovedShare(String documentId) throws Exception {
        ShareSession share = new ShareSession();
        share.id = UUID.randomUUID().toString();
        share.owner = PATIENT_EMAIL;
        share.doctor = DOCTOR_EMAIL;
        share.tokenHash = crypto.sha256(documentId);
        share.encryptedScope = crypto.encrypt(json.writeValueAsString(List.of("Hồ sơ tóm tắt", "Xét nghiệm")));
        share.expiresAt = Instant.now().plusSeconds(600);
        share.qrExpiresAt = share.expiresAt;
        share.consumed = true;
        share.requested = true;
        share.approved = true;
        share.revoked = false;
        share.allowDoctorNotes = true;
        share.createdAt = Instant.now();
        return shares.save(share);
    }

    private Csrf csrf() throws Exception {
        MvcResult result = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        return new Csrf(body.get("token").asText(), cookie);
    }

    private MockHttpSession login(String email, Csrf csrf) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/auth/login")
                .param("username", email)
                .param("password", PASSWORD)
                .cookie(csrf.cookie())
                .header("X-XSRF-TOKEN", csrf.token());
        MvcResult result = mvc.perform(request).andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private record Csrf(String token, Cookie cookie) {
    }
}
