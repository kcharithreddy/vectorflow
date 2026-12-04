package com.vectorflow.service;

import com.vectorflow.exception.GatewayException;
import com.vectorflow.model.ChatMessage;
import com.vectorflow.model.Conversation;
import com.vectorflow.model.User;
import com.vectorflow.repository.ChatMessageRepository;
import com.vectorflow.repository.ConversationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Chat history: conversations owned by a user, and the messages in them.
 *
 * <p>Each turn is recorded in two steps: {@link #prepareTurn} stores the user's
 * question and returns the recent history to send to the model, and
 * {@link #saveAnswer} stores the (possibly partial) streamed answer.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConversationService {

    /** How many previous messages are sent to the model as context. */
    static final int HISTORY_MESSAGES = 10;
    static final int MAX_HISTORY_CHARS = 4000;
    static final int MAX_TITLE = 80;

    private final ConversationRepository conversations;
    private final ChatMessageRepository messages;

    /** What the model needs for one turn. */
    public record Turn(Conversation conversation, String question, List<Map<String, String>> history, boolean created) {}

    /**
     * Start or continue a conversation.
     *
     * @param regenerate drop the last answer and answer the last question again
     */
    @Transactional
    public Turn prepareTurn(User user, String conversationId, String question, boolean regenerate) {
        return prepareTurn(user, conversationId, question, regenerate, false);
    }

    /**
     * @param editLast replace the last question (and its answer) with {@code question},
     *                 like editing your last message in ChatGPT
     */
    @Transactional
    public Turn prepareTurn(User user, String conversationId, String question, boolean regenerate, boolean editLast) {
        if (editLast && !regenerate) {
            Conversation conv = requireOwned(user, conversationId);
            List<ChatMessage> recent = recentNewestFirst(conv, HISTORY_MESSAGES + 2);
            int i = 0;
            while (i < recent.size() && ChatMessage.ASSISTANT.equals(recent.get(i).getRole())) {
                messages.delete(recent.get(i++));
            }
            if (i >= recent.size()) {
                throw GatewayException.badRequest("There is no question to edit");
            }
            messages.delete(recent.get(i));
            List<ChatMessage> before = new ArrayList<>(recent.subList(i + 1, recent.size()));
            if (before.size() > HISTORY_MESSAGES) {
                before = new ArrayList<>(before.subList(0, HISTORY_MESSAGES));
            }
            messages.save(ChatMessage.builder()
                    .id(UUID.randomUUID()).conversation(conv).role(ChatMessage.USER).content(question).build());
            touch(conv);
            return new Turn(conv, question, toHistory(before), false);
        }
        if (regenerate) {
            Conversation conv = requireOwned(user, conversationId);
            List<ChatMessage> recent = recentNewestFirst(conv, HISTORY_MESSAGES + 2);
            int i = 0;
            while (i < recent.size() && ChatMessage.ASSISTANT.equals(recent.get(i).getRole())) {
                messages.delete(recent.get(i++));
            }
            if (i >= recent.size()) {
                throw GatewayException.badRequest("There is no question to regenerate");
            }
            ChatMessage lastQuestion = recent.get(i);
            List<ChatMessage> before = new ArrayList<>(recent.subList(i + 1, recent.size()));
            return new Turn(conv, lastQuestion.getContent(), toHistory(before), false);
        }

        boolean created = conversationId == null || conversationId.isBlank();
        Conversation conv = created ? create(user, question) : requireOwned(user, conversationId);
        List<Map<String, String>> history = created ? List.of() : toHistory(recentNewestFirst(conv, HISTORY_MESSAGES));
        messages.save(ChatMessage.builder()
                .id(UUID.randomUUID()).conversation(conv).role(ChatMessage.USER).content(question).build());
        touch(conv);
        return new Turn(conv, question, history, created);
    }

    /** Store an assistant answer (complete, or partial if the user pressed Stop). */
    @Transactional
    public void saveAnswer(UUID conversationId, String content, List<Map<String, Object>> sources, Double confidence) {
        saveAnswer(conversationId, content, sources, confidence, null, null);
    }

    /** @param answerType "documents" or "general" (which badge the UI shows); @param model the model that answered */
    @Transactional
    public void saveAnswer(UUID conversationId, String content, List<Map<String, Object>> sources, Double confidence,
                           String answerType, String model) {
        saveAnswer(UUID.randomUUID(), conversationId, content, sources, confidence, answerType, model);
    }

    /** @param messageId id for the answer, announced to the client up front so it can rate the answer */
    @Transactional
    public void saveAnswer(UUID messageId, UUID conversationId, String content, List<Map<String, Object>> sources,
                           Double confidence, String answerType, String model) {
        if (content == null || content.isBlank()) {
            return;
        }
        conversations.findById(conversationId).ifPresent(conv -> {
            messages.save(ChatMessage.builder()
                    .id(messageId).conversation(conv).role(ChatMessage.ASSISTANT)
                    .content(content.strip()).sources(sources).confidence(confidence)
                    .answerType(answerType).model(model).build());
            touch(conv);
        });
    }

    @Transactional(readOnly = true)
    public List<Conversation> list(User user, int limit) {
        return conversations.findByUserOrderByUpdatedAtDesc(user, PageRequest.of(0, limit));
    }

    @Transactional(readOnly = true)
    public List<ChatMessage> messages(Conversation conversation) {
        return messages.findByConversationOrderByCreatedAtAsc(conversation);
    }

    static final int MAX_FEEDBACK_NOTE = 500;
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
    private static final java.util.regex.Pattern SHARE_TOKEN = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{43}");

    /** A shared conversation as anonymous viewers see it. */
    public record SharedView(Conversation conversation, List<ChatMessage> messages) {}

    /**
     * Create (or refresh) the read-only link for one of the user's conversations.
     * The link shows the conversation up to now; sharing again updates the snapshot
     * but keeps the same link.
     */
    @Transactional
    public Conversation share(User user, String conversationId) {
        Conversation conv = requireOwned(user, conversationId);
        if (conv.getShareToken() == null) {
            byte[] bytes = new byte[32]; // 256 bits: links can't be guessed
            RANDOM.nextBytes(bytes);
            conv.setShareToken(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        }
        conv.setSharedAt(LocalDateTime.now());
        return conversations.save(conv);
    }

    /** Turn the link off; the old link stops working immediately. */
    @Transactional
    public Conversation unshare(User user, String conversationId) {
        Conversation conv = requireOwned(user, conversationId);
        conv.setShareToken(null);
        conv.setSharedAt(null);
        return conversations.save(conv);
    }

    /** What a share link shows: the messages up to the moment it was (last) shared. */
    @Transactional(readOnly = true)
    public SharedView shared(String token) {
        if (token == null || !SHARE_TOKEN.matcher(token).matches()) {
            throw GatewayException.notFound("This link is invalid or has been turned off");
        }
        Conversation conv = conversations.findByShareToken(token)
                .orElseThrow(() -> GatewayException.notFound("This link is invalid or has been turned off"));
        List<ChatMessage> visible = messages.findByConversationOrderByCreatedAtAsc(conv).stream()
                .filter(m -> !m.getCreatedAt().isAfter(conv.getSharedAt()))
                .toList();
        return new SharedView(conv, visible);
    }

    /**
     * Thumbs up (1), thumbs down (-1) or clear (0) one of the user's own assistant answers,
     * with an optional note ("what was wrong?").
     */
    @Transactional
    public ChatMessage rate(User user, String messageId, int rating, String note) {
        if (rating < -1 || rating > 1) {
            throw GatewayException.badRequest("rating must be 1 (helpful), -1 (not helpful) or 0 (clear)");
        }
        UUID id = InputValidator.uuid(messageId, "id");
        ChatMessage message = messages.findById(id)
                .filter(m -> m.getConversation().getUser().getId().equals(user.getId()))
                .orElseThrow(() -> GatewayException.notFound("Message not found"));
        if (!ChatMessage.ASSISTANT.equals(message.getRole())) {
            throw GatewayException.badRequest("Only answers can be rated");
        }
        String cleanNote = note == null || note.isBlank() || rating == 0 ? null : note.strip();
        if (cleanNote != null && cleanNote.length() > MAX_FEEDBACK_NOTE) {
            throw GatewayException.badRequest("note must be at most " + MAX_FEEDBACK_NOTE + " characters");
        }
        message.setFeedback(rating == 0 ? null : (short) rating);
        message.setFeedbackNote(cleanNote);
        message.setFeedbackAt(rating == 0 ? null : LocalDateTime.now());
        return messages.save(message);
    }

    @Transactional
    public Conversation rename(User user, String conversationId, String title) {
        Conversation conv = requireOwned(user, conversationId);
        conv.setTitle(InputValidator.requireText(title, "title", MAX_TITLE));
        conv.setUpdatedAt(LocalDateTime.now());
        return conversations.save(conv);
    }

    @Transactional
    public void delete(User user, String conversationId) {
        conversations.delete(requireOwned(user, conversationId)); // messages cascade in the DB
    }

    /** Users can only ever see their own conversations; anything else looks like "not found". */
    @Transactional(readOnly = true)
    public Conversation requireOwned(User user, String conversationId) {
        UUID id = InputValidator.uuid(conversationId, "conversationId");
        return conversations.findByIdAndUser(id, user)
                .orElseThrow(() -> GatewayException.notFound("Conversation not found"));
    }

    // ------------------------------------------------------------------

    private Conversation create(User user, String question) {
        return conversations.save(Conversation.builder()
                .id(UUID.randomUUID()).user(user).title(titleFrom(question)).build());
    }

    private void touch(Conversation conv) {
        conv.setUpdatedAt(LocalDateTime.now());
        conversations.save(conv);
    }

    private List<ChatMessage> recentNewestFirst(Conversation conv, int limit) {
        return messages.findByConversationOrderByCreatedAtDesc(conv, PageRequest.of(0, limit));
    }

    /** Newest-first messages -> chronological [{role, content}] for the model. */
    static List<Map<String, String>> toHistory(List<ChatMessage> newestFirst) {
        List<Map<String, String>> history = new ArrayList<>();
        for (ChatMessage m : newestFirst) {
            String content = m.getContent();
            if (content.length() > MAX_HISTORY_CHARS) {
                content = content.substring(0, MAX_HISTORY_CHARS);
            }
            history.add(Map.of("role", m.getRole(), "content", content));
        }
        Collections.reverse(history);
        return history;
    }

    static String titleFrom(String question) {
        String t = question.strip().replaceAll("\\s+", " ");
        return t.length() <= MAX_TITLE ? t : t.substring(0, MAX_TITLE - 1).strip() + "…";
    }
}
