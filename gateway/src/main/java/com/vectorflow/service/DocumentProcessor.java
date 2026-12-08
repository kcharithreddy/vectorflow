package com.vectorflow.service;

import com.vectorflow.audit.AuditLog;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Document;
import com.vectorflow.model.dto.Metadata;
import com.vectorflow.repository.DocumentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Embeds uploaded documents in the background, so an upload returns as soon as the
 * file has been read instead of waiting for chunking and embedding.
 *
 * <ul>
 *   <li>A bounded worker pool ({@code app.ingestion.workers}) with a bounded queue: when it is
 *       full, uploads are refused with HTTP 503 instead of piling up in memory.</li>
 *   <li>The document row moves {@code processing -> completed | failed}; a failure keeps a
 *       short, user-facing reason in {@code status_message}.</li>
 *   <li>A document deleted while it was being processed has its vectors removed afterwards,
 *       so nothing orphaned stays searchable.</li>
 *   <li>Rows stuck in {@code processing} (the server stopped mid-way) are marked failed after
 *       {@code app.ingestion.stale-after}, so the list never shows a spinner forever.</li>
 *   <li>The trace context is carried into the worker, so the AI-service call stays part of the
 *       upload's trace; shutdown waits for running jobs.</li>
 * </ul>
 */
@Component
@Slf4j
public class DocumentProcessor implements DisposableBean {

    static final String BUSY = "Too many documents are being processed right now - please try again in a minute";
    static final String INTERRUPTED = "Processing was interrupted (the server restarted) - delete it and upload it again";
    static final String UNEXPECTED = "Processing failed unexpectedly - delete it and upload it again";
    static final int MAX_MESSAGE = 500;

    private final VectorSearchService vectorSearchService;
    private final DocumentRepository documentRepository;
    private final AuditLog audit;
    private final MeterRegistry registry;
    private final Duration staleAfter;
    private final ThreadPoolTaskExecutor executor;

    public DocumentProcessor(VectorSearchService vectorSearchService,
                             DocumentRepository documentRepository,
                             AuditLog audit,
                             MeterRegistry registry,
                             @Value("${app.ingestion.workers:2}") int workers,
                             @Value("${app.ingestion.queue-capacity:50}") int queueCapacity,
                             @Value("${app.ingestion.stale-after:PT15M}") Duration staleAfter) {
        this.vectorSearchService = vectorSearchService;
        this.documentRepository = documentRepository;
        this.audit = audit;
        this.registry = registry;
        this.staleAfter = staleAfter;

        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(workers);
        executor.setMaxPoolSize(workers);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("ingest-");
        executor.setTaskDecorator(new ContextPropagatingTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.initialize();
        // executor.queued / executor.active / executor.completed{name="document.ingestion"}
        new ExecutorServiceMetrics(executor.getThreadPoolExecutor(), "document.ingestion", List.of()).bindTo(registry);
    }

    /**
     * Queue a saved {@code processing} document for embedding.
     *
     * @throws GatewayException (503) when the queue is full; the document is marked failed
     */
    public void submit(Document document, String content, Metadata metadata, String userEmail) {
        UUID id = document.getId();
        String title = document.getTitle();
        try {
            executor.execute(() -> process(id, title, content, metadata, userEmail));
        } catch (TaskRejectedException e) {
            fail(id, BUSY);
            registry.counter("vectorflow.ingestion.rejected").increment();
            throw GatewayException.unavailable(BUSY, e);
        }
    }

    void process(UUID id, String title, String content, Metadata metadata, String userEmail) {
        Timer.Sample timer = Timer.start(registry);
        String outcome = "failed";
        try {
            var result = vectorSearchService.ingest(id.toString(), title, content, metadata);
            boolean completed = Document.STATUS_COMPLETED.equalsIgnoreCase(result.status());

            var row = documentRepository.findById(id);
            if (row.isEmpty()) {
                // Deleted while we were embedding it: don't leave its chunks searchable.
                vectorSearchService.deleteDocument(id.toString());
                outcome = "deleted";
                return;
            }
            Document document = row.get();
            document.setStatus(completed ? Document.STATUS_COMPLETED : Document.STATUS_FAILED);
            document.setChunkCount(result.chunk_count() != null ? result.chunk_count() : 0);
            document.setStatusMessage(completed ? null : truncate(result.message()));
            documentRepository.save(document);
            outcome = completed ? "completed" : "failed";
            audit.event("DOCUMENT_INGEST", "id", id, "title", title, "user", userEmail, "status", document.getStatus());
        } catch (GatewayException e) {
            log.warn("Processing document {} failed: {}", id, e.getMessage());
            fail(id, e.getMessage());
        } catch (RuntimeException e) {
            log.error("Processing document {} failed", id, e);
            fail(id, UNEXPECTED);
        } finally {
            timer.stop(Timer.builder("vectorflow.ingestion.duration")
                    .description("Time to chunk, embed and store an uploaded document")
                    .tag("outcome", outcome)
                    .serviceLevelObjectives(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(15),
                            Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(180))
                    .register(registry));
        }
    }

    /** Mark documents stuck in {@code processing} as failed (e.g. after a restart). */
    @Scheduled(fixedDelayString = "${app.ingestion.stale-check-interval:PT1M}", initialDelayString = "PT30S")
    public int failStaleDocuments() {
        List<Document> stale = documentRepository.findByStatusAndUpdatedAtBefore(
                Document.STATUS_PROCESSING, LocalDateTime.now().minus(staleAfter));
        for (Document d : stale) {
            d.setStatus(Document.STATUS_FAILED);
            d.setStatusMessage(INTERRUPTED);
        }
        if (!stale.isEmpty()) {
            documentRepository.saveAll(stale);
            log.warn("Marked {} document(s) stuck in processing as failed", stale.size());
        }
        return stale.size();
    }

    private void fail(UUID id, String message) {
        try {
            documentRepository.findById(id).ifPresent(d -> {
                d.setStatus(Document.STATUS_FAILED);
                d.setStatusMessage(truncate(message));
                documentRepository.save(d);
            });
        } catch (RuntimeException e) {
            log.error("Could not mark document {} as failed", id, e);
        }
    }

    static String truncate(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE - 1) + "…";
    }

    @Override
    public void destroy() {
        executor.shutdown();  // waits up to 60 s for running jobs (graceful shutdown)
    }
}
