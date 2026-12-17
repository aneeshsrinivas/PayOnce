# PayOnce Distributed Tracing (Phase 8)

- **Library:** `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp` (Spring Boot 3.4.1 managed).
- **Sampling:** `management.tracing.sampling.probability=${PAYONCE_TRACING_SAMPLE_RATE:1.0}` (100% in local sandbox; configurable lower rate for deployment).
- **Exporter:** OTLP HTTP to `http://localhost:4318/v1/traces` (Grafana Tempo) with bounded async export so telemetry outages never block financial processing.
- **Correlation:** `CorrelationIdFilter` sets `MDC["correlationId"]` and `X-Correlation-ID` response header alongside `traceId` and `spanId`.
