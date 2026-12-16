# PayOnce Observability Architecture (Phase 8)

- **Metrics:** Micrometer + `micrometer-registry-prometheus` exposed at `GET /actuator/prometheus` (low-cardinality labels only; never UUIDs, emails, or tokens).
- **Tracing:** `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp` exporting OTLP HTTP to Tempo (`http://localhost:4318/v1/traces`) with bounded timeouts so telemetry outages never block financial processing.
- **Correlation:** `CorrelationIdFilter` validates/generates `X-Correlation-ID` (`^[A-Za-z0-9._-]{1,64}$`), sets `MDC`, returns it in response headers, and clears `MDC` in `finally`.
- **Monitoring Stack:** Optional `observability` Docker Compose profile (`prometheus:9090`, `tempo:3200/4318`, `grafana:3000`) bound to `127.0.0.1`.
