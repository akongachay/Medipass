package vn.medipass;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Instant;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
class SecurityAlertService {
    private final SecurityAlertRepository alerts;
    private final FcmPushService push;

    SecurityAlertService(SecurityAlertRepository alerts, FcmPushService push) {
        this.alerts = alerts;
        this.push = push;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    synchronized void record(String category, String severity, String source, String description) {
        Instant now = Instant.now();
        String safeSource = source == null || source.isBlank() ? "unknown" : source.substring(0, Math.min(source.length(), 160));
        SecurityAlert alert = alerts.findFirstByCategoryAndSourceAndAcknowledgedFalseAndLastSeenAtAfterOrderByLastSeenAtDesc(
                category, safeSource, now.minus(Duration.ofMinutes(15)))
            .orElseGet(SecurityAlert::new);
        if (alert.id == null) {
            alert.category = category;
            alert.severity = severity;
            alert.source = safeSource;
            alert.description = description.substring(0, Math.min(description.length(), 500));
            alert.createdAt = now;
            alert.occurrences = 0;
            alert.acknowledged = false;
        }
        alert.lastSeenAt = now;
        alert.occurrences++;
        alerts.save(alert);
        push.notifyAdministrators(category);
    }

    @Transactional(readOnly = true)
    java.util.List<Map<String, Object>> list() {
        return alerts.findTop100ByOrderByLastSeenAtDesc().stream().map(alert -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", alert.id);
            row.put("category", alert.category);
            row.put("severity", alert.severity);
            row.put("source", alert.source);
            row.put("description", alert.description);
            row.put("createdAt", alert.createdAt);
            row.put("lastSeenAt", alert.lastSeenAt);
            row.put("occurrences", alert.occurrences);
            row.put("acknowledged", alert.acknowledged);
            return row;
        }).toList();
    }

    @Transactional
    void acknowledge(Long id) {
        SecurityAlert alert = alerts.findById(id)
            .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "Security alert not found."));
        alert.acknowledged = true;
    }

    @Transactional
    void anonymizeSource(String source) {
        alerts.findBySource(source).forEach(alert -> alert.source = "deleted account");
    }
}
