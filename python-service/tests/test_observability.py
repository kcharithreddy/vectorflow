"""Metrics at /metrics, token/latency accounting, and trace-id propagation."""

import logging
from types import SimpleNamespace

from opentelemetry import trace
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
from prometheus_client import REGISTRY

import observability as obs
from tests.test_llm_service import FakeChat, collect, make_service


def sample(name, **labels):
    return REGISTRY.get_sample_value(name, labels) or 0.0


def test_metrics_endpoint_is_open_and_lists_request_metrics(client):
    client.get("/health")
    client.get("/no-such-page")
    r = client.get("/metrics")
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/plain")
    assert 'vectorflow_ai_http_requests_total{method="GET",route="/health",status="200"}' in r.text
    # Unknown URLs share one series instead of creating one per path.
    assert 'route="unmatched",status="404"' in r.text
    assert "/no-such-page" not in r.text


def test_route_templates_keep_ids_out_of_labels(client):
    client.get("/api/documents/123e4567-e89b-12d3-a456-426614174000")
    text = client.get("/metrics").text
    assert 'route="/api/documents/{document_id}"' in text
    assert "123e4567" not in text


class UsageStreamChat:
    """Streams a reply and then a final usage-only chunk, like stream_options.include_usage."""

    def __init__(self):
        self.calls = []

    async def create(self, **kwargs):
        self.calls.append(kwargs)

        async def gen():
            for p in ["Hello ", "there"]:
                yield SimpleNamespace(choices=[SimpleNamespace(delta=SimpleNamespace(content=p), logprobs=None)], usage=None)
            yield SimpleNamespace(choices=[], usage=SimpleNamespace(prompt_tokens=42, completion_tokens=7))

        return gen()


async def test_streamed_answers_record_tokens_latency_and_outcome(settings, embedding_service, fake_qdrant):
    chat = UsageStreamChat()
    svc = make_service(settings, embedding_service, fake_qdrant, chat)
    model = settings.llm_model
    before = (sample("vectorflow_ai_llm_tokens_total", model=model, type="prompt"),
              sample("vectorflow_ai_llm_tokens_total", model=model, type="completion"),
              sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer_stream", outcome="ok"),
              sample("vectorflow_ai_llm_first_token_seconds_count", model=model))

    events = await collect(svc.ask_stream_async("Hi", mode="general"))

    assert events[-1]["event"] == "done"
    assert chat.calls[0]["stream_options"] == {"include_usage": True}
    after = (sample("vectorflow_ai_llm_tokens_total", model=model, type="prompt"),
             sample("vectorflow_ai_llm_tokens_total", model=model, type="completion"),
             sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer_stream", outcome="ok"),
             sample("vectorflow_ai_llm_first_token_seconds_count", model=model))
    assert [a - b for a, b in zip(after, before)] == [42, 7, 1, 1]


async def test_a_stopped_stream_is_counted_as_cancelled(settings, embedding_service, fake_qdrant):
    svc = make_service(settings, embedding_service, fake_qdrant, UsageStreamChat())
    model = settings.llm_model
    before = sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer_stream", outcome="cancelled")
    stream = svc.ask_stream_async("Hi", mode="general")
    await stream.__anext__()  # first token, then the client goes away
    await stream.aclose()
    assert sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer_stream", outcome="cancelled") == before + 1


async def test_retrieval_and_plain_answers_are_measured(settings, embedding_service, fake_qdrant):
    fake_qdrant.search_results = [{"id": "1", "score": 0.6, "document_id": "d1", "title": "Doc", "text": "x"}]
    svc = make_service(settings, embedding_service, fake_qdrant, FakeChat())
    model = settings.llm_model
    retrievals = sample("vectorflow_ai_retrieval_duration_seconds_count")
    answers = sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer", outcome="ok")
    embeds = sample("vectorflow_ai_embedding_requests_total", outcome="ok")
    await svc.ask_async("q?")
    assert sample("vectorflow_ai_retrieval_duration_seconds_count") == retrievals + 1
    assert sample("vectorflow_ai_llm_requests_total", model=model, purpose="answer", outcome="ok") == answers + 1
    assert sample("vectorflow_ai_embedding_requests_total", outcome="ok") == embeds + 1


def test_incoming_traceparent_is_continued_and_logged(client, caplog):
    provider = trace.get_tracer_provider()
    assert isinstance(provider, TracerProvider)
    exporter = InMemorySpanExporter()
    provider.add_span_processor(SimpleSpanProcessor(exporter))
    trace_id = "4bf92f3577b34da6a3ce929d0e0e4736"
    r = client.get("/api/models", headers={"traceparent": f"00-{trace_id}-00f067aa0ba902b7-01"})
    assert r.status_code == 200
    spans = [s for s in exporter.get_finished_spans() if s.kind.name == "SERVER"]
    assert spans and all(format(s.context.trace_id, "032x") == trace_id for s in spans)


def test_log_records_carry_the_trace_id():
    record = logging.LogRecord("t", logging.INFO, __file__, 1, "msg", None, None)
    obs.TraceIdFilter().filter(record)
    assert record.trace_id == "-"  # outside any request
    tracer = trace.get_tracer("test")
    with tracer.start_as_current_span("work") as span:
        obs.TraceIdFilter().filter(record)
        assert record.trace_id == format(span.get_span_context().trace_id, "032x")


def test_usage_without_numbers_is_ignored():
    obs.record_usage("m", None)
    obs.record_usage("m", SimpleNamespace(prompt_tokens=None, completion_tokens=0))


def test_client_spans_are_named_after_host_and_path():
    import httpx
    req = SimpleNamespace(method=b"POST", url=httpx.URL("https://api.openai.com/v1/chat/completions?x=1"))
    assert obs._client_span_name(req) == "POST api.openai.com /v1/chat/completions"
    raw = SimpleNamespace(method=b"GET", url=(b"http", b"qdrant", 6333, b"/collections/documents?wait=true"))
    assert obs._client_span_name(raw) == "GET qdrant /collections/documents"


def test_streamed_chunks_do_not_create_spans(client):
    exporter = InMemorySpanExporter()
    trace.get_tracer_provider().add_span_processor(SimpleSpanProcessor(exporter))
    client.get("/api/models")
    names = [s.name for s in exporter.get_finished_spans()]
    assert names and not any("http send" in n or "http receive" in n for n in names)
