package vn.medipass;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

@Service
class DeviceIdentityService {
    private static final Logger log = LoggerFactory.getLogger(DeviceIdentityService.class);
    private final TrustedDeviceRepository devices;
    private final SecurityAlertService alerts;

    DeviceIdentityService(TrustedDeviceRepository devices, SecurityAlertService alerts) {
        this.devices = devices;
        this.alerts = alerts;
    }

    String labelForAudit(String owner, HttpServletRequest request) {
        TrustedDevice device = verifiedDevice(owner, request);
        if (device == null) {
            alerts.record("UNVERIFIED_DEVICE_ACCESS", "LOW", owner,
                "A health record request did not carry a valid registered-device signature.");
            return "Unverified device";
        }
        return device.label + " (" + device.id + ")";
    }

    TrustedDevice requireVerifiedDevice(String owner, HttpServletRequest request) {
        TrustedDevice device = verifiedDevice(owner, request);
        if (device == null) {
            alerts.record("DEVICE_SIGNATURE_INVALID", "HIGH", owner,
                "A device-protected request did not carry a valid registered-device signature.");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A valid registered-device signature is required.");
        }
        device.lastSeenAt = Instant.now();
        return device;
    }

    private TrustedDevice verifiedDevice(String owner, HttpServletRequest request) {
        String id = request.getHeader("X-MediPass-Device-ID");
        String timestamp = request.getHeader("X-MediPass-Device-Time");
        String signatureValue = request.getHeader("X-MediPass-Device-Signature");
        if (id == null || timestamp == null || signatureValue == null) {
            return null;
        }
        TrustedDevice device = devices.findByOwnerAndId(owner, id).orElse(null);
        if (device == null || !device.active) {
            return null;
        }
        try {
            long timestampMillis = Long.parseLong(timestamp);
            Instant signedAt = Instant.ofEpochMilli(timestampMillis);
            Instant now = Instant.now();
            Duration allowedSkew = Duration.ofMinutes(5);
            if (signedAt.isBefore(now.minus(allowedSkew)) || signedAt.isAfter(now.plus(allowedSkew))) {
                return null;
            }
            String payload = request.getMethod() + "|" + request.getRequestURI() + "|" + timestamp + "|" + id;
            byte[] keyBytes = Base64.getDecoder().decode(device.publicKey);
            var publicKey = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(keyBytes));
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(publicKey);
            verifier.update(payload.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(signatureValue)) ? device : null;
        } catch (Exception error) {
            log.warn("Could not verify a registered-device signature.");
            return null;
        }
    }
}
