"""Metrics and tracing for the AI service.

Metrics (Prometheus text format at ``GET /metrics``):

* ``vectorflow_ai_http_requests_total{method, route, status}`` and
  ``vectorflow_ai_http_request_duration_seconds{method, route}``: every API call,
  by route template (``/api/ask/stream``, never raw paths, so series stay bounded)
* ``vectorflow_ai_llm_requests_total{model, purpose, outcome}`` and
  ``vectorflow_ai_llm_duration_seconds{model, purpose}``: chat-model calls
  (``answer``, ``answer_stream``, ``rewrite``)
* ``vectorflow_ai_llm_first_token_seconds{model}``: time to the first streamed token
* ``vectorflow_ai_llm_tokens_total{model, type}``: prompt / completion tokens, i.e. cost
* ``vectorflow_ai_embedding_requests_total{outcome}`` and ``vectorflow_ai_embedding_tokens_total``
* ``vectorflow_ai_retrieval_duration_seconds`` and ``vectorflow_ai_retrieved_chunks``
* ``vectorflow_ai_chunks_ingested_total``

Tracing (OpenTelemetry): incoming requests continue the gateway's W3C ``traceparent``,
and calls to OpenAI and Qdrant (both over httpx) become child spans. Spans are exported
over OTLP only when ``OTEL_EXPORTER_OTLP_ENDPOINT`` (or ``..._TRACES_ENDPOINT``) is set;
otherwise trace ids still appear in the logs, which is enough to follow one request
through both services.
"""

from __future__ import annotations

import logging
import os
import time
from contextlib import contextmanager
from typing import Iterator, Optional

from opentelemetry import trace
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Histogram, disable_created_metrics, generate_latest
from starlette.requests import Request
from starlette.responses import Response

logger = logging.getLogger("vectorflow")

SERVICE_NAME = "vectorflow-ai-service"
disable_created_metrics()  # the *_created series double the output and Prometheus doesn't need them
tracer = trace.get_tracer("vectorflow.ai")

# Seconds; LLM calls take far longer than ordinary requests.
_FAST_BUCKETS = (0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10)
_LLM_BUCKETS = (0.1, 0.25, 0.5, 1, 2, 3, 5, 8, 13, 21, 34, 60, 120)

HTTP_REQUESTS = Counter(
    "vectorflow_ai_http_requests", "API requests", ["method", "route", "status"])
HTTP_DURATION = Histogram(
    "vectorflow_ai_http_request_duration_seconds", "API request duration (until the response starts)",
    ["method", "route"], buckets=_LLM_BUCKETS)
LLM_REQUESTS = Counter(
    "vectorflow_ai_llm_requests", "Chat model calls", ["model", "purpose", "outcome"])
LLM_DURATION = Histogram(
    "vectorflow_ai_llm_duration_seconds", "Chat model call duration (streams: until the last token)",
    ["model", "purpose"], buckets=_LLM_BUCKETS)
LLM_FIRST_TOKEN = Histogram(
    "vectorflow_ai_llm_first_token_seconds", "Time to the first streamed token", ["model"], buckets=_LLM_BUCKETS)
LLM_TOKENS = Counter(
    "vectorflow_ai_llm_tokens", "Tokens used by chat model calls", ["model", "type"])
EMBEDDING_REQUESTS = Counter(
    "vectorflow_ai_embedding_requests", "Embedding API calls", ["outcome"])
EMBEDDING_TOKENS = Counter(
    "vectorflow_ai_embedding_tokens", "Tokens sent to the embedding API")
RETRIEVAL_DURATION = Histogram(
    "vectorflow_ai_retrieval_duration_seconds", "Question embedding + hybrid search", buckets=_FAST_BUCKETS)
RETRIEVED_CHUNKS = Histogram(
    "vectorflow_ai_retrieved_chunks", "Passages retrieved per question", buckets=(0, 1, 2, 3, 4, 5, 6, 8, 10, 15, 20))
CHUNKS_INGESTED = Counter(
    "vectorflow_ai_chunks_ingested", "Chunks stored in the vector database")


def record_usage(model: str, usage) -> None:
    """Count tokens from an OpenAI ``usage`` object (absent on some responses)."""
    if usage is None:
        return
    prompt = getattr(usage, "prompt_tokens", None)
    completion = getattr(usage, "completion_tokens", None)
    if isinstance(prompt, int) and prompt > 0:
        LLM_TOKENS.labels(model, "prompt").inc(prompt)
    if isinstance(completion, int) and completion > 0:
        LLM_TOKENS.labels(model, "completion").inc(completion)


@contextmanager
def timed(histogram: Histogram, *labels: str) -> Iterator[None]:
    start = time.perf_counter()
    try:
        yield
    finally:
        (histogram.labels(*labels) if labels else histogram).observe(time.perf_counter() - start)


# ----------------------------------------------------------------------------
# HTTP metrics
# ----------------------------------------------------------------------------

def _route(request: Request) -> str:
    route = request.scope.get("route")
    path = getattr(route, "path", None)
    return path or "unmatched"  # unknown URLs share one series


async def metrics_middleware(request: Request, call_next):
    if request.url.path == "/metrics":
        return await call_next(request)
    start = time.perf_counter()
    status = 500
    try:
        response = await call_next(request)
        status = response.status_code
        return response
    finally:
        route = _route(request)
        HTTP_REQUESTS.labels(request.method, route, str(status)).inc()
        HTTP_DURATION.labels(request.method, route).observe(time.perf_counter() - start)


async def metrics_endpoint(_: Request) -> Response:
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)


# ----------------------------------------------------------------------------
# Tracing and log correlation
# ----------------------------------------------------------------------------

class TraceIdFilter(logging.Filter):
    """Adds ``trace_id`` to every log record ("-" outside a request)."""

    def filter(self, record: logging.LogRecord) -> bool:
        ctx = trace.get_current_span().get_span_context()
        record.trace_id = format(ctx.trace_id, "032x") if ctx.is_valid else "-"
        return True


LOG_FORMAT = "%(asctime)s %(levelname)-7s [%(trace_id)s] %(name)s - %(message)s"


def configure_logging(level: str) -> None:
    logging.basicConfig(level=level.upper(), format=LOG_FORMAT)
    for handler in logging.getLogger().handlers:
        if not any(isinstance(f, TraceIdFilter) for f in handler.filters):
            handler.addFilter(TraceIdFilter())


def otlp_endpoint() -> Optional[str]:
    return os.getenv("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT") or os.getenv("OTEL_EXPORTER_OTLP_ENDPOINT") or None


def setup_tracing(app) -> None:
    """Install the tracer provider and instrument FastAPI and httpx (OpenAI, Qdrant)."""
    from opentelemetry.instrumentation.fastapi import FastAPIInstrumentor
    from opentelemetry.instrumentation.httpx import HTTPXClientInstrumentor
    from opentelemetry.sdk.resources import Resource
    from opentelemetry.sdk.trace import TracerProvider
    from opentelemetry.sdk.trace.export import BatchSpanProcessor

    if not isinstance(trace.get_tracer_provider(), TracerProvider):
        provider = TracerProvider(resource=Resource.create({"service.name": SERVICE_NAME}))
        endpoint = otlp_endpoint()
        if endpoint:
            from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
            provider.add_span_processor(BatchSpanProcessor(OTLPSpanExporter()))
            logger.info("Exporting traces to %s", endpoint)
        trace.set_tracer_provider(provider)

    # No span per streamed chunk ("http send"): an answer would produce hundreds.
    FastAPIInstrumentor.instrument_app(app, excluded_urls="health,metrics", exclude_spans=["receive", "send"])
    instrumentor = HTTPXClientInstrumentor()
    if not instrumentor.is_instrumented_by_opentelemetry:
        instrumentor.instrument(request_hook=_name_client_span, async_request_hook=_async_name_client_span)


def _client_span_name(request) -> str:
    """'POST api.openai.com /v1/chat/completions' instead of a bare 'POST'."""
    text = lambda v: v.decode() if isinstance(v, (bytes, bytearray)) else str(v)
    url = request.url
    if isinstance(url, tuple):  # raw transport form: (scheme, host, port, target)
        host, path = url[1], url[3]
    else:
        host, path = url.host, url.path
    return f"{text(request.method)} {text(host)} {text(path).split('?')[0]}"


def _name_client_span(span, request, *_) -> None:
    if span and span.is_recording():
        span.update_name(_client_span_name(request))


async def _async_name_client_span(span, request, *_) -> None:
    _name_client_span(span, request)
