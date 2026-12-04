"""Chat with a document: answers limited to chosen documents."""

import uuid

import pytest
from pydantic import ValidationError
from qdrant_client import AsyncQdrantClient

from models.schemas import SearchFilter
from services.embedding_service import Chunk
from services.qdrant_service import QdrantService
from tests.test_llm_service import FakeChat, make_service

DOC = {"id": "1", "score": 0.05, "document_id": "d1", "title": "Handbook", "text": "Rotations last a week."}


@pytest.fixture
async def qdrant(settings):
    svc = QdrantService(settings=settings, client=AsyncQdrantClient(location=":memory:"))
    yield svc
    await svc.close()


async def test_scoped_search_only_returns_the_chosen_documents(qdrant):
    a, b, c = (str(uuid.uuid4()) for _ in range(3))
    for doc in (a, b, c):
        await qdrant.upsert_chunks_async(doc, doc[:4], [Chunk("On-call notes", "On-call notes", 1)], [[1.0, 0.0, 0.0]])
    hits = await qdrant.search_async([1.0, 0.0, 0.0], limit=10, filters={"document_ids": [a, c]}, query_text="on-call")
    assert {h["document_id"] for h in hits} == {a, c}


async def test_scoped_questions_ignore_the_relevance_cut_off(settings, embedding_service, fake_qdrant):
    """'Summarize this document' resembles no passage, but must still use the document."""
    fake_qdrant.search_results = [DOC]
    chat = FakeChat(reply="It covers on-call rotations [1].")
    svc = make_service(settings, embedding_service, fake_qdrant, chat)
    result = await svc.ask_async("Summarize this document", mode="documents", filters={"document_ids": ["d1"]})
    assert fake_qdrant.last_search["min_score"] is None
    assert result["answer_type"] == "documents" and result["sources"][0]["document_id"] == "d1"


async def test_unscoped_questions_keep_the_relevance_cut_off(settings, embedding_service, fake_qdrant):
    svc = make_service(settings, embedding_service, fake_qdrant, FakeChat())
    await svc.ask_async("Anything?", mode="documents", filters={"category": "ops"})
    assert fake_qdrant.last_search["min_score"] == settings.ask_min_relevance


def test_document_ids_are_validated_and_deduplicated():
    d = str(uuid.uuid4())
    assert SearchFilter(document_ids=[d, d.upper()]).document_ids == [d]
    assert SearchFilter(document_ids=[]).is_empty()
    assert not SearchFilter(document_ids=[d]).is_empty()
    with pytest.raises(ValidationError):
        SearchFilter(document_ids=["not-a-uuid"])
    with pytest.raises(ValidationError):
        SearchFilter(document_ids=[str(uuid.uuid4()) for _ in range(21)])


def test_document_ids_reach_the_search_filters():
    from routers.search import filters_to_dict
    d = str(uuid.uuid4())
    assert filters_to_dict(SearchFilter(document_ids=[d])) == {"document_ids": [d]}


def test_ask_endpoint_rejects_bad_document_ids(client):
    r = client.post("/api/ask", json={"question": "Summarize", "filters": {"document_ids": ["nope"]}})
    assert r.status_code == 422
