package vn.medipass;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
class FcmPushService {
    private static final Logger log = LoggerFactory.getLogger(FcmPushService.class);
    private static final String FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

    private final String projectId;
    private final String serviceAccountPath;
    private final TrustedDeviceRepository devices;
    private final AccountRepository accounts;
    private final CryptoService crypto;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final AtomicBoolean missingConfigReported = new AtomicBoolean();
    private GoogleCredentials credentials;

    FcmPushService(@Value("${medipass.fcm.project-id:}") String projectId,
            @Value("${medipass.fcm.service-account:}") String serviceAccountPath,
            TrustedDeviceRepository devices, AccountRepository accounts,
            CryptoService crypto, ObjectMapper json) {
        this.projectId = projectId;
        this.serviceAccountPath = serviceAccountPath;
        this.devices = devices;
        this.accounts = accounts;
        this.crypto = crypto;
        this.json = json;
    }

    @Async
    void notifyOwner(String owner, String kind) {
        notifyUser(owner, kind, "MediPass", "Có cập nhật mới cần bạn xem trong ứng dụng.", null);
    }

    @Async
    void notifyUser(String email, String kind, String title, String body, String shareId) {
        if (email == null || email.isBlank())
            return;
        sendToDevices(devices.findByOwnerAndActiveTrue(email), kind, title, body, shareId);
    }

    @Async
    void notifyAdministrators(String kind) {
        accounts.findAll().stream()
                .filter(account -> account.role == AccountRole.ADMIN && account.canAuthenticate())
                .forEach(account -> sendToDevices(
                        devices.findByOwnerAndActiveTrue(account.email),
                        kind,
                        "MediPass",
                        "Có cập nhật mới cần bạn xem trong ứng dụng.",
                        null));
    }

    private void sendToDevices(List<TrustedDevice> targets, String kind, String title, String body, String shareId) {
        if (targets.isEmpty())
            return;
        if (projectId.isBlank() || serviceAccountPath.isBlank()) {
            if (missingConfigReported.compareAndSet(false, true)) {
                log.warn(
                        "FCM is not configured; push delivery is disabled until project ID and service-account path are set.");
            }
            return;
        }
        for (TrustedDevice device : targets) {
            if (device.encryptedFcmToken == null || device.encryptedFcmToken.isBlank())
                continue;
            try {
                String token = crypto.decrypt(device.encryptedFcmToken);
                send(token, kind, title, body, shareId);
            } catch (Exception error) {
                log.error("FCM delivery failed for registered device {}.", device.id, error);
            }
        }
    }

    private void send(String token, String kind, String title, String body, String shareId) throws Exception {
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("title", title);
        data.put("body", body);
        data.put("kind", kind);
        if (shareId != null && !shareId.isBlank()) {
            data.put("shareId", shareId);
        }
        byte[] payload = json.writeValueAsBytes(Map.of("message", Map.of(
                "token", token,
                "data", data,
                "android", Map.of("priority", "HIGH"))));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://fcm.googleapis.com/v1/projects/" + projectId + "/messages:send"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + accessToken())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("FCM returned HTTP " + response.statusCode() + ".");
        }
    }

    private synchronized String accessToken() throws Exception {
        if (credentials == null) {
            try (InputStream input = Files.newInputStream(Path.of(serviceAccountPath))) {
                credentials = GoogleCredentials.fromStream(input).createScoped(List.of(FCM_SCOPE));
            }
        }
        credentials.refreshIfExpired();
        if (credentials.getAccessToken() == null) {
            credentials.refresh();
        }
        return credentials.getAccessToken().getTokenValue();
    }
}
