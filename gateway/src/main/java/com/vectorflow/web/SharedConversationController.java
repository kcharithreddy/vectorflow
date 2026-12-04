package com.vectorflow.web;

import com.vectorflow.model.ChatMessage;
import com.vectorflow.ratelimit.RateLimiter;
import com.vectorflow.service.ConversationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Public, read-only view of a shared conversation. No login needed: the 256-bit
 * token in the link is the credential. Only the question/answer content is
 * exposed - never the owner, ratings or feedback notes.
 */
@RestController
@RequestMapping("/api/shared")
@RequiredArgsConstructor
public class SharedConversationController {

    private final ConversationService conversationService;
    private final RateLimiter rateLimiter;

    public record SharedMessage(String role, String content, List<Map<String, Object>> sources,
                                String answerType, String model, String createdAt) {
        static SharedMessage from(ChatMessage m) {
            return new SharedMessage(m.getRole(), m.getContent(), m.getSources() == null ? List.of() : m.getSources(),
                    m.getAnswerType(), m.getModel(), m.getCreatedAt().toString());
        }
    }

    public record SharedConversation(String title, String sharedAt, List<SharedMessage> messages) {}

    @GetMapping("/{token}")
    public ResponseEntity<SharedConversation> view(@PathVariable String token, HttpServletRequest request) {
        Object ip = request.getAttribute(ClientIpFilter.ATTRIBUTE);
        rateLimiter.checkSharedView(ip == null ? request.getRemoteAddr() : ip.toString());
        var shared = conversationService.shared(token);
        var body = new SharedConversation(shared.conversation().getTitle(), shared.conversation().getSharedAt().toString(),
                shared.messages().stream().map(SharedMessage::from).toList());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Robots-Tag", "noindex, nofollow")
                .header("Referrer-Policy", "no-referrer")
                .body(body);
    }
}
