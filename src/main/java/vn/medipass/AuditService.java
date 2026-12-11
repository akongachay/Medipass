package vn.medipass;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AuditService {
    private static final String SYSTEM_IDENTITY = "SYSTEM";

    private final AuditEventRepository events;
    private final AccountRepository accounts;
    private final byte[] key;

    public AuditService(AuditEventRepository events, AccountRepository accounts,
                        @Value("${medipass.audit-key}") String secret) {
        this.events = events;
        this.accounts = accounts;
        this.key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) {
            throw new IllegalStateException("MEDIPASS_AUDIT_KEY must contain at least 32 characters");
        }
    }

    @Transactional
    public void append(String actor, String action, String resource) {
        append(actor, actor, action, resource);
    }

    @Transactional
    public synchronized void append(String actor, String subjectOwner, String action, String resource) {
        append(actor, subjectOwner, action, resource, null);
    }

    @Transactional
    public synchronized void append(String actor, String subjectOwner, String action, String resource, String device) {
        List<AuditEvent> rows = events.findAllByOrderBySequenceAsc();
        migrateLegacyIdentities(rows);
        String previous = rows.isEmpty() ? "GENESIS" : rows.get(rows.size() - 1).mac;
        Map<String, String> generated = new HashMap<>();
        String actorRef = identityReference(actor, generated);
        String ownerRef = identityReference(subjectOwner, generated);
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String mac = sign(eventValue(at, actorRef, ownerRef, action, resource, device, previous));
        events.save(new AuditEvent(at, actorRef, ownerRef, action, resource, device, previous, mac));
    }

    @Transactional
    public Map<String, Object> verify() {
        List<AuditEvent> rows = events.findAllByOrderBySequenceAsc();
        migrateLegacyIdentities(rows);
        String expectedPrevious = "GENESIS";
        Long broken = null;
        for (AuditEvent event : rows) {
            String expected = sign(eventValue(event.at, event.actor, event.subjectOwner, event.action,
                event.resource, event.device, expectedPrevious));
            if (!Objects.equals(expected, event.mac) || !Objects.equals(event.previousMac, expectedPrevious)) {
                broken = event.sequence;
                break;
            }
            expectedPrevious = event.mac;
        }
        return Map.of("valid", broken == null, "events", rows.size(), "brokenAt", broken == null ? 0L : broken);
    }

    @Transactional
    public List<Map<String, Object>> list() {
        List<AuditEvent> rows = events.findAllByOrderBySequenceAsc();
        migrateLegacyIdentities(rows);
        Map<String, String> activeLabels = activeIdentityLabels();
        return rows.stream().map(event -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sequence", event.sequence);
            row.put("at", event.at);
            row.put("actor", identityLabel(event.actor, activeLabels));
            row.put("action", event.action);
            row.put("resource", event.resource);
            row.put("mac", event.mac);
            return row;
        }).toList();
    }

    @Transactional
    public List<Map<String, Object>> listForOwner(String owner) {
        List<AuditEvent> allRows = events.findAllByOrderBySequenceAsc();
        migrateLegacyIdentities(allRows);
        Account account = accounts.findByEmailIgnoreCase(owner).orElse(null);
        if (account == null || account.auditIdentity == null) {
            return List.of();
        }
        Map<String, String> activeLabels = activeIdentityLabels();
        return events.findBySubjectOwnerOrderBySequenceAsc(reference(account.auditIdentity)).stream().map(event -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sequence", event.sequence);
            row.put("at", event.at);
            row.put("actor", identityLabel(event.actor, activeLabels));
            row.put("action", event.action);
            row.put("resource", event.resource);
            row.put("device", event.device == null ? "Unknown device" : event.device);
            return row;
        }).toList();
    }

    @Transactional
    synchronized void migrateLegacyIdentities(List<AuditEvent> rows) {
        if (rows.stream().noneMatch(event -> !isOpaqueReference(event.actor)
            || !isOpaqueReference(event.subjectOwner))) {
            return;
        }
        Map<String, String> references = new HashMap<>();
        for (AuditEvent event : rows) {
            event.actor = migrateReference(event.actor, references);
            event.subjectOwner = migrateReference(event.subjectOwner, references);
        }
        rechain(rows);
    }

    private String migrateReference(String identity, Map<String, String> references) {
        if (isOpaqueReference(identity)) {
            return identity;
        }
        if (SYSTEM_IDENTITY.equals(identity)) {
            return SYSTEM_IDENTITY;
        }
        return references.computeIfAbsent(identity, value -> accounts.findByEmailIgnoreCase(value)
            .map(account -> reference(ensureAuditIdentity(account)))
            .orElseGet(() -> reference(UUID.randomUUID().toString())));
    }

    private String identityReference(String identity, Map<String, String> generated) {
        if (identity == null || identity.isBlank() || SYSTEM_IDENTITY.equals(identity)) {
            return SYSTEM_IDENTITY;
        }
        if (isOpaqueReference(identity)) {
            return identity;
        }
        return accounts.findByEmailIgnoreCase(identity)
            .map(account -> reference(ensureAuditIdentity(account)))
            .orElseGet(() -> generated.computeIfAbsent(identity, ignored -> reference(UUID.randomUUID().toString())));
    }

    private String ensureAuditIdentity(Account account) {
        if (account.auditIdentity == null || account.auditIdentity.isBlank()) {
            account.auditIdentity = UUID.randomUUID().toString();
            accounts.save(account);
        }
        return account.auditIdentity;
    }

    private void rechain(List<AuditEvent> rows) {
        String previous = "GENESIS";
        for (AuditEvent event : rows) {
            event.previousMac = previous;
            event.mac = sign(eventValue(event.at, event.actor, event.subjectOwner,
                event.action, event.resource, event.device, previous));
            previous = event.mac;
        }
        events.saveAll(rows);
        events.flush();
    }

    private Map<String, String> activeIdentityLabels() {
        return accounts.findAll().stream()
            .filter(account -> account.auditIdentity != null)
            .collect(Collectors.toMap(account -> reference(account.auditIdentity), account -> account.email));
    }

    private static String identityLabel(String reference, Map<String, String> activeLabels) {
        if (SYSTEM_IDENTITY.equals(reference)) {
            return SYSTEM_IDENTITY;
        }
        return activeLabels.getOrDefault(reference, "deleted account");
    }

    private static String reference(String identity) {
        return "acct:" + identity;
    }

    private static boolean isOpaqueReference(String identity) {
        return SYSTEM_IDENTITY.equals(identity) || identity.startsWith("acct:");
    }

    private static String eventValue(Instant at, String actor, String owner, String action,
                                     String resource, String device, String previous) {
        String base = at + "|" + actor + "|" + owner + "|" + action + "|" + resource + "|";
        return device == null ? base + previous : base + device + "|" + previous;
    }

    private String sign(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) {
            throw new IllegalStateException("Could not sign audit event.", error);
        }
    }
}
