package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class ClinicalInsightController {
    private final FamilyMemberRepository familyMembers;
    private final HealthRecordRepository records;
    private final PatientProfileRepository profiles;
    private final HealthDocumentRepository documents;
    private final AccountRepository accounts;
    private final CryptoService crypto;
    private final AuditService audit;
    private final ObjectMapper json;

    ClinicalInsightController(FamilyMemberRepository familyMembers, HealthRecordRepository records,
            PatientProfileRepository profiles, HealthDocumentRepository documents, AccountRepository accounts,
            CryptoService crypto, AuditService audit, ObjectMapper json) {
        this.familyMembers = familyMembers;
        this.records = records;
        this.profiles = profiles;
        this.documents = documents;
        this.accounts = accounts;
        this.crypto = crypto;
        this.audit = audit;
        this.json = json;
    }

    @GetMapping("/family")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> listFamily(Authentication authentication) {
        return familyMembers.findByOwnerOrderByCreatedAtAsc(authentication.getName()).stream()
                .map(this::familyView).toList();
    }

    @PostMapping("/family")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> createFamilyMember(Authentication authentication, @Valid @RequestBody FamilyMemberInput input) {
        if (input.dateOfBirth() != null && !input.dateOfBirth().isBlank()) {
            try {
                LocalDate.parse(input.dateOfBirth().trim());
            } catch (java.time.DateTimeException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày sinh cần đúng định dạng YYYY-MM-DD.");
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("displayName", input.displayName().trim());
        payload.put("relationship", input.relationship().trim());
        payload.put("dateOfBirth", input.dateOfBirth() == null ? "" : input.dateOfBirth().trim());
        payload.put("bloodType", input.bloodType() == null ? "" : input.bloodType().trim());
        payload.put("allergies", input.allergies() == null ? "" : input.allergies().trim());
        payload.put("notes", input.notes() == null ? "" : input.notes().trim());
        FamilyMember member = new FamilyMember(UUID.randomUUID().toString(), authentication.getName(),
                encrypt(payload), Instant.now());
        familyMembers.save(member);
        audit.append(authentication.getName(), "FAMILY_MEMBER_CREATED", member.id);
        return familyView(member);
    }

    @DeleteMapping("/family/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, String> deleteFamilyMember(Authentication authentication, @PathVariable String id) {
        FamilyMember member = familyMembers.findByIdAndOwner(id, authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        familyMembers.delete(member);
        audit.append(authentication.getName(), "FAMILY_MEMBER_DELETED", id);
        return Map.of("status", "deleted");
    }

    @GetMapping(value = "/fhir/patient", produces = "application/fhir+json")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    ResponseEntity<Map<String, Object>> fhirExport(Authentication authentication) {
        String email = authentication.getName();
        Account account = accounts.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        List<Map<String, Object>> entries = new ArrayList<>();
        Map<String, Object> patient = new LinkedHashMap<>();
        patient.put("resourceType", "Patient");
        patient.put("id", "self");
        patient.put("name", List.of(Map.of("text", account.fullName)));
        entries.add(Map.of("resource", patient));
        Map<String, Object> profile = profiles.findById(email)
                .map(row -> decrypt(row.encryptedPayload)).orElse(Map.of());
        addTextResources(entries, "AllergyIntolerance", profile.get("allergies"));
        addTextResources(entries, "Condition", profile.get("chronicConditions"));
        addTextResources(entries, "MedicationStatement", profile.get("currentMedications"));
        for (HealthRecord record : records.findByOwnerOrderByCreatedAtDesc(email)) {
            Map<String, Object> payload = decrypt(record.encryptedPayload);
            Object medications = payload.get("medications");
            if (medications instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> medication) {
                        String name = Objects.toString(medication.get("name"), "").trim();
                        if (!name.isBlank()) {
                            entries.add(Map.of("resource", medicationStatement(name, record.id)));
                        }
                    }
                }
            }
            Object lab = payload.get("labResult");
            if (lab instanceof Map<?, ?> result) {
                String testName = Objects.toString(result.get("testName"), "").trim();
                if (!testName.isBlank()) {
                    Map<String, Object> observation = new LinkedHashMap<>();
                    observation.put("resourceType", "Observation");
                    observation.put("status", "final");
                    observation.put("code", Map.of("text", testName));
                    observation.put("subject", Map.of("reference", "Patient/self"));
                    observation.put("valueString", Objects.toString(result.get("value"), "") + " "
                            + Objects.toString(result.get("unit"), ""));
                    entries.add(Map.of("resource", observation));
                }
            }
        }
        for (HealthDocument document : documents.findByOwnerOrderByCreatedAtDesc(email)) {
            Map<String, Object> reference = new LinkedHashMap<>();
            reference.put("resourceType", "DocumentReference");
            reference.put("status", "current");
            reference.put("description", document.title);
            reference.put("type", Map.of("text", document.type));
            reference.put("subject", Map.of("reference", "Patient/self"));
            reference.put("date", document.createdAt.toString());
            entries.add(Map.of("resource", reference));
        }
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("resourceType", "Bundle");
        bundle.put("type", "collection");
        bundle.put("timestamp", Instant.now().toString());
        bundle.put("entry", entries);
        audit.append(email, "FHIR_EXPORT", entries.size() + " resources");
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"medipass-fhir.json\"")
                .contentType(MediaType.parseMediaType("application/fhir+json"))
                .body(bundle);
    }

    private void addTextResources(List<Map<String, Object>> entries, String resourceType, Object raw) {
        String text = Objects.toString(raw, "").trim();
        if (text.isBlank()) {
            return;
        }
        for (String part : text.split("[,;\\n]")) {
            String item = part.trim();
            if (item.isBlank()) {
                continue;
            }
            Map<String, Object> resource = new LinkedHashMap<>();
            resource.put("resourceType", resourceType);
            resource.put("subject", Map.of("reference", "Patient/self"));
            if ("AllergyIntolerance".equals(resourceType)) {
                resource.put("clinicalStatus", Map.of("text", "active"));
                resource.put("code", Map.of("text", item));
                resource.put("patient", Map.of("reference", "Patient/self"));
            } else if ("Condition".equals(resourceType)) {
                resource.put("clinicalStatus", Map.of("text", "active"));
                resource.put("code", Map.of("text", item));
            } else {
                resource.put("status", "active");
                resource.put("medicationCodeableConcept", Map.of("text", item));
            }
            entries.add(Map.of("resource", resource));
        }
    }

    private static Map<String, Object> medicationStatement(String name, String recordId) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("resourceType", "MedicationStatement");
        resource.put("status", "active");
        resource.put("medicationCodeableConcept", Map.of("text", name));
        resource.put("subject", Map.of("reference", "Patient/self"));
        resource.put("note", List.of(Map.of("text", "HealthRecord/" + recordId)));
        return resource;
    }

    private Map<String, Object> familyView(FamilyMember member) {
        Map<String, Object> result = new LinkedHashMap<>(decrypt(member.encryptedPayload));
        result.put("id", member.id);
        result.put("createdAt", member.createdAt);
        return result;
    }

    private Map<String, Object> decrypt(String encrypted) {
        try {
            return json.readValue(crypto.decrypt(encrypted), new TypeReference<>() {
            });
        } catch (Exception error) {
            throw new IllegalStateException("Could not read encrypted clinical data.", error);
        }
    }

    private String encrypt(Object value) {
        try {
            return crypto.encrypt(json.writeValueAsString(value));
        } catch (Exception error) {
            throw new IllegalArgumentException("Could not encode clinical data.", error);
        }
    }

    record FamilyMemberInput(@NotBlank @Size(max = 80) String displayName,
            @NotBlank @Size(max = 40) String relationship,
            @Size(max = 40) String dateOfBirth,
            @Size(max = 120) String bloodType,
            @Size(max = 2000) String allergies,
            @Size(max = 2000) String notes) {
    }
}
