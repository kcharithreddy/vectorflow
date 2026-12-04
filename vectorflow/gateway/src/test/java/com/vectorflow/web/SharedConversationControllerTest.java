package com.vectorflow.web;

import com.vectorflow.model.ChatMessage;
import com.vectorflow.model.Conversation;
import com.vectorflow.ratelimit.RateLimiter;
import com.vectorflow.service.ConversationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class SharedConversationControllerTest {

    @Test
    void showsContentButNoPrivateFieldsAndIsNotCached() {
        ConversationService service = mock(ConversationService.class);
        RateLimiter limiter = mock(RateLimiter.class);
        Conversation conv = Conversation.builder().id(UUID.randomUUID()).title("Leave policy")
                .sharedAt(LocalDateTime.now()).build();
        ChatMessage answer = ChatMessage.builder().id(UUID.randomUUID()).conversation(conv).role("assistant")
                .content("Twenty days [1].").sources(List.of(Map.of("title", "HR"))).answerType("documents")
                .model("gpt-4o-mini").feedback((short) -1).feedbackNote("private note").createdAt(LocalDateTime.now()).build();
        when(service.shared("tok")).thenReturn(new ConversationService.SharedView(conv, List.of(answer)));

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(ClientIpFilter.ATTRIBUTE, "203.0.113.9");
        var response = new SharedConversationController(service, limiter).view("tok", request);

        verify(limiter).checkSharedView("203.0.113.9");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getHeaders().getFirst("X-Robots-Tag")).contains("noindex");
        var body = response.getBody();
        assertThat(body.title()).isEqualTo("Leave policy");
        assertThat(body.messages()).singleElement().satisfies(m -> {
            assertThat(m.content()).isEqualTo("Twenty days [1].");
            assertThat(m.answerType()).isEqualTo("documents");
        });
        assertThat(body.toString()).doesNotContain("private note");
    }

    @Test
    void rateLimitedBeforeLookingAnythingUp() {
        ConversationService service = mock(ConversationService.class);
        RateLimiter limiter = mock(RateLimiter.class);
        doThrow(new RateLimitExceededException("Too many requests", 60)).when(limiter).checkSharedView("1.2.3.4");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("1.2.3.4");
        assertThatThrownBy(() -> new SharedConversationController(service, limiter).view("tok", request))
                .isInstanceOf(RateLimitExceededException.class);
        verifyNoInteractions(service);
    }
}
