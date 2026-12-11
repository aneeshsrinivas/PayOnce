package com.payonce.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SecurityAuditLogger {
    private static final Logger log = LoggerFactory.getLogger("SECURITY_AUDIT");

    public void logEvent(String eventType, String actorId, String merchantId, String detail) {
        log.info("security_event={} actor={} merchant={} detail={}",
                sanitize(eventType), sanitize(actorId), sanitize(merchantId), sanitize(detail));
    }

    private String sanitize(String value) {
        if (value == null) return "none";
        return value.replace('\r', '_').replace('\n', '_').replace('\t', '_');
    }
}
