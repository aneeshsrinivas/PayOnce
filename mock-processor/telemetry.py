"""Official OpenTelemetry SDK instrumentation for PayOnce Mock Processor."""
import os
from contextlib import contextmanager

try:
    from opentelemetry import trace
    from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
    from opentelemetry.sdk.resources import Resource
    from opentelemetry.sdk.trace import TracerProvider
    from opentelemetry.sdk.trace.export import BatchSpanProcessor
    from opentelemetry.trace import SpanKind, Status, StatusCode
    from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

    _SERVICE_NAME = os.environ.get("OTEL_SERVICE_NAME", "payonce-mock-processor")
    _OTLP_ENDPOINT = os.environ.get("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", "http://tempo:4318/v1/traces")
    _provider = TracerProvider(resource=Resource.create({"service.name": _SERVICE_NAME}))
    _exporter = OTLPSpanExporter(endpoint=_OTLP_ENDPOINT, timeout=2)
    _provider.add_span_processor(BatchSpanProcessor(_exporter, max_queue_size=512, schedule_delay_millis=1000))
    trace.set_tracer_provider(_provider)
    _tracer = trace.get_tracer("payonce.mock_processor", "1.0.0")
    _propagator = TraceContextTextMapPropagator()
    OTEL_AVAILABLE = True
except Exception:
    _tracer = None
    _propagator = None
    OTEL_AVAILABLE = False


@contextmanager
def start_server_span(method: str, path: str, headers):
    if not OTEL_AVAILABLE or _tracer is None:
        yield None
        return
    try:
        carrier = {k.lower(): v for k, v in headers.items()} if headers else {}
        ctx = _propagator.extract(carrier=carrier)
        span_name = f"{method} {path.split('?')[0]}"
        with _tracer.start_as_current_span(span_name, context=ctx, kind=SpanKind.SERVER) as span:
            span.set_attribute("http.method", method)
            span.set_attribute("http.target", path.split("?")[0])
            yield span
    except Exception:
        yield None
