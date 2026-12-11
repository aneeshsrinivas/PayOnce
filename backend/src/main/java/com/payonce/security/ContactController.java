package com.payonce.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/contact")
public class ContactController {
    private final SecurityAuditLogger auditLogger;

    public ContactController(SecurityAuditLogger auditLogger) {
        this.auditLogger = auditLogger;
    }

    public record ContactRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Email String email,
            @NotBlank @Size(max = 160) String subject,
            @NotBlank @Size(max = 2000) String message) {}

    @PostMapping
    public ResponseEntity<Map<String, String>> submit(@Valid @RequestBody ContactRequest req) {
        auditLogger.logEvent("CONTACT_SUBMITTED", req.email(), "none", "subject=" + req.subject());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "status", "UNCONFIGURED_LOCAL_SANDBOX",
                "message", "SMTP delivery is not configured in this local sandbox. Your message was validated and logged locally."
        ));
    }
}
