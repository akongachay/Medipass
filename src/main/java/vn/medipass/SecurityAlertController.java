package vn.medipass;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/security-alerts")
class SecurityAlertController {
    private final SecurityAlertService alerts;

    SecurityAlertController(SecurityAlertService alerts) {
        this.alerts = alerts;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    List<Map<String, Object>> list() {
        return alerts.list();
    }

    @PostMapping("/{id}/acknowledge")
    @PreAuthorize("hasRole('ADMIN')")
    Map<String, String> acknowledge(@PathVariable Long id) {
        alerts.acknowledge(id);
        return Map.of("status", "acknowledged");
    }
}
