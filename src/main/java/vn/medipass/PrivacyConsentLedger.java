package vn.medipass;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

final class PrivacyConsentPolicy {
    static final String VERSION = "2026-12-11-v1";
    static final String TEXT = "MediPass xử lý thông tin tài khoản và hồ sơ sức khỏe để cung cấp chức năng quản lý hồ sơ, nhắc thuốc/tái khám và chia sẻ dữ liệu với bác sĩ chỉ sau khi bạn duyệt. Bạn có thể xuất dữ liệu, rút lại đồng ý hoặc xóa tài khoản trong ứng dụng.";
    static final List<String> SCOPES = List.of(
        "account_management", "health_record_storage", "medication_reminders", "patient_approved_sharing"
    );

    private PrivacyConsentPolicy() {}

    static String hash() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(TEXT.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception error) {
            throw new IllegalStateException("Could not fingerprint the privacy notice.", error);
        }
    }
}

@Service
class PrivacyConsentLedger {
    private final ConsentRecordRepository records;

    PrivacyConsentLedger(ConsentRecordRepository records) {
        this.records = records;
    }

    @Transactional
    void accept(String owner) {
        save(owner, PrivacyConsentPolicy.VERSION, PrivacyConsentPolicy.hash(),
            PrivacyConsentPolicy.TEXT, String.join(",", PrivacyConsentPolicy.SCOPES), "ACCEPTED");
    }

    @Transactional
    void withdraw(Account account) {
        String version = account.consentPolicyVersion == null ? PrivacyConsentPolicy.VERSION : account.consentPolicyVersion;
        String hash = account.consentPolicyHash == null ? PrivacyConsentPolicy.hash() : account.consentPolicyHash;
        String text = account.consentPolicyText == null ? PrivacyConsentPolicy.TEXT : account.consentPolicyText;
        String scopes = account.consentScopes == null
            ? String.join(",", PrivacyConsentPolicy.SCOPES) : account.consentScopes;
        save(account.email, version, hash, text, scopes, "WITHDRAWN");
    }

    @Transactional(readOnly = true)
    List<Map<String, Object>> history(String owner) {
        return records.findByOwnerOrderByRecordedAtAsc(owner).stream().map(record -> Map.<String, Object>of(
            "policyVersion", record.policyVersion,
            "policyHash", record.policyHash,
            "policyText", record.policyText,
            "scopes", record.scopes,
            "action", record.action,
            "recordedAt", record.recordedAt
        )).toList();
    }

    private void save(String owner, String version, String hash, String text, String scopes, String action) {
        records.save(new ConsentRecord(owner, version, hash, text, scopes, action, Instant.now()));
    }
}
