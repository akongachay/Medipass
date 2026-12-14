package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

final class ShareSessionSupport {
    static final List<String> ALLOWED_SCOPES = List.of(
            "Hồ sơ tóm tắt", "Đơn thuốc", "Ghi chú", "Xét nghiệm", "Lần khám", "Tài liệu");
    static final Set<String> ALLOWED_SCOPE_SET = Set.copyOf(ALLOWED_SCOPES);
    static final Set<Integer> ALLOWED_LOOKBACK_MONTHS = Set.of(3, 6, 12);
    static final Set<Integer> ALLOWED_QR_TTL_MINUTES = Set.of(2, 5, 10);
    static final Set<Integer> ALLOWED_MAX_VIEWS = Set.of(1, 3, 5);
    static final Set<Integer> ALLOWED_EXTENSION_MINUTES = Set.of(15, 30);
    static final int MAX_SELECTED_ITEMS = 50;

    private ShareSessionSupport() {
    }

    record ShareFilter(Integer lookbackMonths, List<String> selectedRecordIds, List<String> selectedDocumentIds) {
        static ShareFilter empty() {
            return new ShareFilter(null, List.of(), List.of());
        }

        boolean hasSpecificSelection() {
            return !selectedRecordIds.isEmpty() || !selectedDocumentIds.isEmpty();
        }
    }

    static String normalizeToken(String raw) {
        if (raw == null)
            return "";
        String trimmed = raw.trim();
        int hash = trimmed.indexOf('#');
        return hash >= 0 ? trimmed.substring(hash + 1).trim() : trimmed;
    }

    static List<String> validateScopes(List<String> requestedScopes) {
        if (requestedScopes == null || requestedScopes.isEmpty()) {
            throw new IllegalArgumentException("Hãy chọn ít nhất một phạm vi chia sẻ.");
        }
        List<String> normalized = new ArrayList<>();
        for (String scope : requestedScopes) {
            if (scope == null || !ALLOWED_SCOPE_SET.contains(scope)) {
                throw new IllegalArgumentException("Phạm vi chia sẻ không hợp lệ: " + scope);
            }
            if (!normalized.contains(scope)) {
                normalized.add(scope);
            }
        }
        return normalized;
    }

    static ShareFilter validateAndBuildFilter(Integer lookbackMonths,
            List<String> selectedRecordIds,
            List<String> selectedDocumentIds) {
        if (lookbackMonths != null && !ALLOWED_LOOKBACK_MONTHS.contains(lookbackMonths)) {
            throw new IllegalArgumentException("Khoảng thời gian chia sẻ chỉ hỗ trợ 3, 6 hoặc 12 tháng.");
        }
        List<String> recIds = cleanIds(selectedRecordIds);
        List<String> docIds = cleanIds(selectedDocumentIds);
        if (recIds.size() + docIds.size() > MAX_SELECTED_ITEMS) {
            throw new IllegalArgumentException("Chỉ được chọn tối đa " + MAX_SELECTED_ITEMS + " bản ghi cụ thể.");
        }
        return new ShareFilter(lookbackMonths, recIds, docIds);
    }

    private static List<String> cleanIds(List<String> ids) {
        if (ids == null || ids.isEmpty())
            return List.of();
        List<String> cleaned = new ArrayList<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                String trimmed = id.trim();
                if (!cleaned.contains(trimmed))
                    cleaned.add(trimmed);
            }
        }
        return cleaned;
    }

    static List<String> readScopes(ShareSession share, CryptoService crypto, ObjectMapper json) {
        try {
            return json.readValue(crypto.decrypt(share.encryptedScope), new TypeReference<>() {
            });
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted share scope.", error);
        }
    }

    static ShareFilter readFilter(ShareSession share, CryptoService crypto, ObjectMapper json) {
        if (share.encryptedFilter == null || share.encryptedFilter.isBlank()) {
            return ShareFilter.empty();
        }
        try {
            ShareFilter filter = json.readValue(crypto.decrypt(share.encryptedFilter), ShareFilter.class);
            return new ShareFilter(
                    filter.lookbackMonths(),
                    filter.selectedRecordIds() == null ? List.of() : filter.selectedRecordIds(),
                    filter.selectedDocumentIds() == null ? List.of() : filter.selectedDocumentIds());
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted share filter.", error);
        }
    }

    static boolean isRecordAllowed(List<String> scopes, ShareFilter filter,
            String id, String type, String rawDate,
            Instant createdAt, Instant now) {
        if (type == null || !scopes.contains(type)) {
            return false;
        }
        if (!isDateWithinLookback(rawDate, createdAt, filter.lookbackMonths(), now)) {
            return false;
        }
        if (filter.hasSpecificSelection()) {
            return id != null && filter.selectedRecordIds().contains(id);
        }
        return true;
    }

    static boolean isDocumentAllowed(List<String> scopes, ShareFilter filter,
            HealthDocument document, Instant now) {
        if (document.type == null || !scopes.contains(document.type)) {
            return false;
        }
        if (!isDateWithinLookback(document.visitDate, document.createdAt, filter.lookbackMonths(), now)) {
            return false;
        }
        if (filter.hasSpecificSelection()) {
            return filter.selectedDocumentIds().contains(document.id);
        }
        return true;
    }

    private static boolean isDateWithinLookback(String rawDate, Instant fallbackCreatedAt,
            Integer lookbackMonths, Instant now) {
        if (lookbackMonths == null)
            return true;
        Instant cutoff = LocalDate.ofInstant(now, ZoneOffset.UTC)
                .minusMonths(lookbackMonths)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
        Instant itemDate = parseDateOrFallback(rawDate, fallbackCreatedAt);
        return itemDate == null || !itemDate.isBefore(cutoff);
    }

    private static Instant parseDateOrFallback(String rawDate, Instant fallback) {
        if (rawDate != null && !rawDate.isBlank()) {
            String trimmed = rawDate.trim();
            try {
                return Instant.parse(trimmed);
            } catch (Exception ignored) {
                if (trimmed.length() >= 10) {
                    try {
                        return LocalDate.parse(trimmed.substring(0, 10))
                                .atStartOfDay(ZoneOffset.UTC)
                                .toInstant();
                    } catch (Exception ignoredAgain) {
                        // Fall back to entity creation timestamp
                    }
                }
            }
        }
        return fallback;
    }

    static ShareSession requireActiveDoctorShare(ShareSessionRepository shares, String doctor, String shareId,
            Instant now) {
        ShareSession share = shares.findById(shareId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!Objects.equals(share.doctor, doctor) || share.effectiveStatus(now) != ShareStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Phiên chia sẻ không còn hiệu lực.");
        }
        return share;
    }

    static void revokeAndCancelPending(ShareSession share, DoctorContributionRepository contributions,
            String reason, Instant now) {
        share.markRevoked(now, reason);
        if (contributions != null) {
            List<DoctorContribution> pending = contributions.findByShareIdAndStatus(share.id, "PENDING");
            for (DoctorContribution contribution : pending) {
                contribution.status = "CANCELLED";
                contribution.reviewedAt = now;
            }
        }
    }

    static void recordAccess(ShareSession share, int itemCount, Instant now) {
        share.lastAccessedAt = now;
        if (itemCount > 0) {
            share.accessedItemCount += itemCount;
        }
    }
}
