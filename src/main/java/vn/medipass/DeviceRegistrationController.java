package vn.medipass;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/devices")
class DeviceRegistrationController {
    private final TrustedDeviceRepository devices;
    private final DeviceIdentityService identities;
    private final SecurityAlertService alerts;
    private final CryptoService crypto;

    DeviceRegistrationController(TrustedDeviceRepository devices, DeviceIdentityService identities,
                                 SecurityAlertService alerts, CryptoService crypto) {
        this.devices = devices;
        this.identities = identities;
        this.alerts = alerts;
        this.crypto = crypto;
    }

    @PostMapping("/register")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> register(Authentication authentication, @Valid @RequestBody DeviceInput input) {
        try {
            UUID.fromString(input.deviceId());
            KeyFactory.getInstance("EC").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(input.publicKey())));
        } catch (Exception error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid device identity or public key.");
        }
        TrustedDevice device = devices.findById(input.deviceId()).orElse(null);
        if (device != null && !device.owner.equals(authentication.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Device identity is already registered to another account.");
        }
        boolean isNew = device == null;
        boolean hadDevices = devices.countByOwnerAndActiveTrue(authentication.getName()) > 0;
        if (isNew) {
            device = new TrustedDevice();
            device.id = input.deviceId();
            device.owner = authentication.getName();
            device.createdAt = Instant.now();
            device.active = true;
        } else if (!device.publicKey.equals(input.publicKey())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Registered device key cannot be replaced.");
        }
        device.label = input.label().trim();
        device.publicKey = input.publicKey();
        device.lastSeenAt = Instant.now();
        device.active = true;
        devices.save(device);
        if (isNew && hadDevices) {
            alerts.record("NEW_DEVICE_LOGIN", "MEDIUM", authentication.getName(),
                "A new device was enrolled for this account.");
        }
        return Map.of("status", "registered");
    }

    @PostMapping("/push-token")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> registerPushToken(Authentication authentication,
                                          @Valid @RequestBody PushTokenInput input,
                                          HttpServletRequest request) {
        TrustedDevice device = identities.requireVerifiedDevice(authentication.getName(), request);
        if (!device.id.equals(input.deviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Device identity does not match the request.");
        }
        device.encryptedFcmToken = crypto.encrypt(input.token());
        device.lastSeenAt = Instant.now();
        return Map.of("status", "registered");
    }

    @PostMapping("/push-token/remove")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> removePushToken(Authentication authentication,
                                        @Valid @RequestBody DeviceIdInput input,
                                        HttpServletRequest request) {
        TrustedDevice device = identities.requireVerifiedDevice(authentication.getName(), request);
        if (!device.id.equals(input.deviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Device identity does not match the request.");
        }
        device.encryptedFcmToken = null;
        return Map.of("status", "removed");
    }

    @PostMapping("/signals")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> reportSignals(Authentication authentication,
                                      @Valid @RequestBody DeviceSignals signals,
                                      HttpServletRequest request) {
        TrustedDevice device = identities.requireVerifiedDevice(authentication.getName(), request);
        if (signals.rootIndicators()) {
            alerts.record("ROOT_INDICATORS", "HIGH", authentication.getName(),
                "The registered Android device reported root/debug indicators. This client signal is not a hardware attestation.");
        }
        if (signals.emulator()) {
            alerts.record("EMULATOR_ENVIRONMENT", "LOW", authentication.getName(),
                "The registered Android device reported that it may be running in an emulator.");
        }
        device.lastSeenAt = Instant.now();
        return Map.of("status", "recorded");
    }

    record DeviceInput(@NotBlank @Size(max = 36) String deviceId,
                       @NotBlank @Size(max = 180) String label,
                       @NotBlank @Size(max = 512) String publicKey) {}
    record PushTokenInput(@NotBlank @Size(max = 36) String deviceId,
                          @NotBlank @Size(max = 4096) String token) {}
    record DeviceIdInput(@NotBlank @Size(max = 36) String deviceId) {}
    record DeviceSignals(boolean rootIndicators, boolean emulator) {}
}
