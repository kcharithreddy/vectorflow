package com.vectorflow.graphql;

import com.vectorflow.graphql.GraphQlTypes.*;
import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.Document;
import com.vectorflow.model.User;
import com.vectorflow.ratelimit.RateLimiter;
import com.vectorflow.security.GraphQlAuthGuard;
import com.vectorflow.service.DocumentService;
import com.vectorflow.service.InputValidator;
import com.vectorflow.service.VectorSearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

import java.util.List;
import java.util.Map;

@Controller
@RequiredArgsConstructor
@Slf4j
public class QueryResolver {

    private final VectorSearchService vectorSearchService;
    private final DocumentService documentService;
    private final GraphQlAuthGuard authGuard;
    private final RateLimiter rateLimiter;

    /** Semantic search over all ingested documents. */
    @QueryMapping
    public SearchResponse search(
            @Argument String query,
            @Argument Integer limit,
            @Argument FilterInput filters,
            @Argument Double minScore
    ) {
        User user = authGuard.requireAuth();
        String q = InputValidator.requireText(query, "query", 8000);
        rateLimiter.checkAsk(user.getId().toString());
        int l = InputValidator.range(limit, 5, 1, InputValidator.MAX_SEARCH_LIMIT, "limit");
        if (minScore != null && (minScore < 0 || minScore > 1)) {
            throw GatewayException.badRequest("minScore must be between 0 and 1");
        }
        log.info("GraphQL search: '{}' (limit={})", q, l);

        var result = vectorSearchService.search(q, l, filters != null ? filters.toMap() : null, minScore);
        List<SearchResultOutput> results = result.results().stream()
                .map(r -> new SearchResultOutput(
                        r.id(), r.document_id(), r.title(), r.snippet(), r.score(),
                        MetadataOutput.from(r.metadata())))
                .toList();
        return new SearchResponse(results, result.total_count(), result.query());
    }

    /** Full text of a document (its chunks in order), for previewing a cited source. */
    @QueryMapping
    public DocumentContentOutput documentContent(@Argument String id) {
        authGuard.requireAuth();
        String documentId = InputValidator.uuid(id, "id").toString();
        return vectorSearchService.getDocument(documentId)
                .map(d -> {
                    List<DocumentChunkOutput> chunks = d.chunks() == null ? List.of() : d.chunks().stream()
                            .map(c -> new DocumentChunkOutput(c.chunk_index() == null ? 0 : c.chunk_index(),
                                    c.text() == null ? "" : c.text()))
                            .toList();
                    Map<String, Object> meta = d.chunks() == null || d.chunks().isEmpty() || d.chunks().get(0).metadata() == null
                            ? Map.of() : d.chunks().get(0).metadata();
                    return new DocumentContentOutput(documentId, d.title(), MetadataOutput.from(meta), chunks);
                })
                .orElse(null);
    }

    /** Ask a question and get an AI-generated answer grounded in the documents. */
    @QueryMapping
    public AskResponse ask(
            @Argument String question,
            @Argument Integer maxSources,
            @Argument FilterInput filters
    ) {
        User user = authGuard.requireAuth();
        String q = InputValidator.requireText(question, "question", 4000);
        rateLimiter.checkAsk(user.getId().toString());
        int n = InputValidator.range(maxSources, 5, 1, InputValidator.MAX_SOURCES, "maxSources");
        log.info("GraphQL ask: '{}' (maxSources={})", q, n);

        var result = vectorSearchService.ask(q, n, filters != null ? filters.toMap() : null);
        List<SourceOutput> sources = result.sources().stream()
                .map(s -> new SourceOutput(s.document_id(), s.title(), s.snippet(), s.relevance()))
                .toList();
        return new AskResponse(result.answer(), sources, result.confidence(), result.question());
    }

    /** Paginated document list (newest first). Pass mine: true to see only your own uploads. */
    @QueryMapping
    public DocumentPage documents(
            @Argument Integer page,
            @Argument Integer pageSize,
            @Argument Boolean mine
    ) {
        User user = authGuard.requireAuth();
        int p = InputValidator.range(page, 1, 1, Integer.MAX_VALUE, "page");
        int size = InputValidator.range(pageSize, 20, 1, 100, "pageSize");

        Page<Document> result = documentService.list(user, p, size, Boolean.TRUE.equals(mine));
        return new DocumentPage(
                result.getContent().stream().map(DocumentOutput::from).toList(),
                result.getTotalElements(),
                p,
                size,
                result.hasNext());
    }

    /** Current user, or null for anonymous requests. */
    @QueryMapping
    public UserOutput me() {
        User user = authGuard.optionalAuth();
        return user == null ? null : UserOutput.from(user);
    }
}
