package com.payonce.security;

import com.payonce.observability.PayOnceMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SecurityAuditLogger {
    private static final Logger log = LoggerFactory.getLogger("SECURITY_AUDIT");
    private final PayOnceMetrics metrics;

    public SecurityAuditLogger() {
        this(null);
    }

    @Autowired
    public SecurityAuditLogger(PayOnceMetrics metrics) {
        this.metrics = metrics;
    }

    public void logEvent(String eventType, String actorId, String merchantId, String detail) {
        log.info("security_event={} actor={} merchant={} detail={}",
                sanitize(eventType), sanitize(actorId), sanitize(merchantId), sanitize(detail));
        if (metrics != null) {
            if ("RATE_LIMIT_EXCEEDED".equals(eventType)) {
                metrics.recordRateLimitRejected(detail);
            } else if (eventType != null && (eventType.startsWith("LOGIN_") || eventType.startsWith("REFRESH_") || "ACCESS_DENIED".equals(eventType))) {
                metrics.recordAuthEvent(eventType);
            }
        }
    }

    private String sanitize(String value) {
        if (value == null) return "none";
        return value.replace('\r', '_').replace('\n', '_').replace('\t', '_');
    }
}
