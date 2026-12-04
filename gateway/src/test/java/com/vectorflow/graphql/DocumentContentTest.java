package com.vectorflow.graphql;

import com.vectorflow.model.User;
import com.vectorflow.ratelimit.RateLimiter;
import com.vectorflow.security.GraphQlAuthGuard;
import com.vectorflow.service.DocumentService;
import com.vectorflow.service.VectorSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DocumentContentTest {

    private VectorSearchService vectors;
    private GraphQlAuthGuard guard;
    private QueryResolver resolver;

    @BeforeEach
    void setUp() {
        vectors = mock(VectorSearchService.class);
        guard = mock(GraphQlAuthGuard.class);
        resolver = new QueryResolver(vectors, mock(DocumentService.class), guard, mock(RateLimiter.class));
        when(guard.requireAuth()).thenReturn(User.builder().id(UUID.randomUUID()).email("a@x.io").build());
    }

    @Test
    void returnsTheChunksInOrderWithMetadata() {
        String id = UUID.randomUUID().toString();
        when(vectors.getDocument(id)).thenReturn(Optional.of(new VectorSearchService.DocumentChunks(id, "Infra", List.of(
                new VectorSearchService.ChunkDto("c0", 0, "PgBouncer pools connections.", Map.of("category", "ops", "tags", List.of("db"))),
                new VectorSearchService.ChunkDto("c1", 1, "Backups run nightly.", Map.of())), 2)));

        var doc = resolver.documentContent(id);
        assertThat(doc.title()).isEqualTo("Infra");
        assertThat(doc.chunks()).extracting(GraphQlTypes.DocumentChunkOutput::text)
                .containsExactly("PgBouncer pools connections.", "Backups run nightly.");
        assertThat(doc.metadata().category()).isEqualTo("ops");
    }

    @Test
    void unknownDocumentIsNullAndIdsAreValidated() {
        when(vectors.getDocument(anyString())).thenReturn(Optional.empty());
        assertThat(resolver.documentContent(UUID.randomUUID().toString())).isNull();
        assertThatThrownBy(() -> resolver.documentContent("../etc/passwd")).hasMessageContaining("id");
        verify(vectors, times(1)).getDocument(anyString());
    }

    @Test
    void requiresLogin() {
        when(guard.requireAuth()).thenThrow(new AccessDeniedException("Authentication required"));
        assertThatThrownBy(() -> resolver.documentContent(UUID.randomUUID().toString())).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(vectors);
    }
}
