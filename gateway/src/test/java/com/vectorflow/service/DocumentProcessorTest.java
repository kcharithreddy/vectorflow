package com.vectorflow.service;

import com.vectorflow.audit.AuditLog;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Document;
import com.vectorflow.repository.DocumentRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DocumentProcessorTest {

    private VectorSearchService vectors;
    private DocumentRepository repo;
    private SimpleMeterRegistry registry;
    private DocumentProcessor processor;
    private Document doc;

    @BeforeEach
    void setUp() {
        vectors = mock(VectorSearchService.class);
        repo = mock(DocumentRepository.class);
        registry = new SimpleMeterRegistry();
        when(repo.save(any(Document.class))).thenAnswer(inv -> inv.getArgument(0));
        processor = new DocumentProcessor(vectors, repo, new AuditLog(), registry, 1, 1, Duration.ofMinutes(15));
        doc = Document.builder().id(UUID.randomUUID()).title("Notes").status(Document.STATUS_PROCESSING).build();
        when(repo.findById(doc.getId())).thenReturn(Optional.of(doc));
    }

    @AfterEach
    void tearDown() {
        processor.destroy();
    }

    @Test
    void aSubmittedDocumentIsEmbeddedInTheBackgroundAndMarkedCompleted() {
        when(vectors.ingest(eq(doc.getId().toString()), eq("Notes"), eq("body"), any()))
                .thenReturn(new VectorSearchService.IngestResult(doc.getId().toString(), "Notes", 4, "completed", "ok"));

        processor.submit(doc, "body", null, "e@x.io");

        await().atMost(5, TimeUnit.SECONDS).until(() -> Document.STATUS_COMPLETED.equals(doc.getStatus()));
        assertThat(doc.getChunkCount()).isEqualTo(4);
        assertThat(doc.getStatusMessage()).isNull();
        await().atMost(5, TimeUnit.SECONDS).until(() -> registry.find("vectorflow.ingestion.duration")
                .tag("outcome", "completed").timer() != null);
    }

    @Test
    void aFailureKeepsAClientSafeReason() {
        when(vectors.ingest(anyString(), anyString(), anyString(), any()))
                .thenThrow(GatewayException.upstream("AI service is unavailable - please try again shortly", null));

        processor.process(doc.getId(), "Notes", "body", null, "e@x.io");

        assertThat(doc.getStatus()).isEqualTo(Document.STATUS_FAILED);
        assertThat(doc.getStatusMessage()).isEqualTo("AI service is unavailable - please try again shortly");
        assertThat(registry.get("vectorflow.ingestion.duration").tag("outcome", "failed").timer().count()).isEqualTo(1);
    }

    @Test
    void unexpectedErrorsAreNotShownToUsers() {
        when(vectors.ingest(anyString(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("org.postgresql.util.PSQLException: secret internals"));

        processor.process(doc.getId(), "Notes", "body", null, "e@x.io");

        assertThat(doc.getStatus()).isEqualTo(Document.STATUS_FAILED);
        assertThat(doc.getStatusMessage()).isEqualTo(DocumentProcessor.UNEXPECTED);
    }

    @Test
    void anUnsuccessfulResultIsFailedWithTheServiceMessage() {
        when(vectors.ingest(anyString(), anyString(), anyString(), any()))
                .thenReturn(new VectorSearchService.IngestResult(doc.getId().toString(), "Notes", 0, "failed",
                        "No text could be split into chunks"));

        processor.process(doc.getId(), "Notes", "body", null, "e@x.io");

        assertThat(doc.getStatus()).isEqualTo(Document.STATUS_FAILED);
        assertThat(doc.getStatusMessage()).isEqualTo("No text could be split into chunks");
    }

    @Test
    void aDocumentDeletedWhileProcessingHasItsVectorsRemoved() {
        when(repo.findById(doc.getId())).thenReturn(Optional.empty());
        when(vectors.ingest(anyString(), anyString(), anyString(), any()))
                .thenReturn(new VectorSearchService.IngestResult(doc.getId().toString(), "Notes", 4, "completed", "ok"));

        processor.process(doc.getId(), "Notes", "body", null, "e@x.io");

        verify(vectors).deleteDocument(doc.getId().toString());
        verify(repo, never()).save(any());
    }

    @Test
    void whenTheQueueIsFullUploadsAreRefusedWith503AndMarkedFailed() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(vectors.ingest(anyString(), anyString(), anyString(), any())).thenAnswer(inv -> {
            release.await(5, TimeUnit.SECONDS);
            return new VectorSearchService.IngestResult(inv.getArgument(0), "x", 1, "completed", "ok");
        });
        // One worker busy + one queued (capacity 1) -> the third is rejected.
        processor.submit(other(), "a", null, "e@x.io");
        processor.submit(other(), "b", null, "e@x.io");
        Thread.sleep(100);

        try {
            assertThatThrownBy(() -> processor.submit(doc, "c", null, "e@x.io"))
                    .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.isUnavailable()).isTrue())
                    .hasMessage(DocumentProcessor.BUSY);
            assertThat(doc.getStatus()).isEqualTo(Document.STATUS_FAILED);
            assertThat(doc.getStatusMessage()).isEqualTo(DocumentProcessor.BUSY);
            assertThat(registry.get("vectorflow.ingestion.rejected").counter().count()).isEqualTo(1);
            assertThat(registry.get("executor.queued").tag("name", "document.ingestion").gauge().value()).isEqualTo(1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void documentsStuckInProcessingAreMarkedFailed() {
        Document stuck = Document.builder().id(UUID.randomUUID()).title("Old").status(Document.STATUS_PROCESSING).build();
        when(repo.findByStatusAndUpdatedAtBefore(eq(Document.STATUS_PROCESSING), any(LocalDateTime.class)))
                .thenReturn(List.of(stuck));

        assertThat(processor.failStaleDocuments()).isEqualTo(1);

        assertThat(stuck.getStatus()).isEqualTo(Document.STATUS_FAILED);
        assertThat(stuck.getStatusMessage()).isEqualTo(DocumentProcessor.INTERRUPTED);
        verify(repo).saveAll(anyList());
    }

    @Test
    void longMessagesAreTruncated() {
        assertThat(DocumentProcessor.truncate("x".repeat(600))).hasSize(DocumentProcessor.MAX_MESSAGE);
        assertThat(DocumentProcessor.truncate("  ")).isNull();
    }

    private Document other() {
        Document d = Document.builder().id(UUID.randomUUID()).title("x").status(Document.STATUS_PROCESSING).build();
        when(repo.findById(d.getId())).thenReturn(Optional.of(d));
        return d;
    }
}
