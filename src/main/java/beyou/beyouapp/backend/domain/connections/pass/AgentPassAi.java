package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * The one model call of the assistant's own pass.
 *
 * <p>Built like {@code SecondBrainAi}: a stateless structured call with no advisors, no memory
 * and, above all, no tools. The model reads mail other people wrote, and with no tools the
 * worst a hostile mail can do is make it return odd text. Everything it returns is checked by
 * {@link AgentPassService} before a proposal is stored, and a proposal does nothing until the
 * person approves it.
 */
@Component
@Slf4j
public class AgentPassAi {

    /** Below the 100 seconds the proxy and the clients allow for a pass asked for by hand. */
    static final Duration BUDGET = Duration.ofSeconds(75);

    private final ChatClient chatClient;
    private final Resource template;
    private final Duration budget;
    private final ExecutorService attempts = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public AgentPassAi(ChatModel chatModel, @Value("classpath:/prompts/agentPass.st") Resource template) {
        this(chatModel, template, BUDGET);
    }

    /** For tests, which cannot wait out the real budget. */
    AgentPassAi(ChatModel chatModel, Resource template, Duration budget) {
        this.chatClient = ChatClient.builder(chatModel).build();
        this.template = template;
        this.budget = budget;
    }

    /** What the model is asked to return. */
    public record Payload(Boolean quiet, String message, List<Proposal> proposals) {}

    /** One proposal. Every field a kind does not use comes back null or empty. */
    public record Proposal(String kind, String title, String reason, String date, String time, String start,
            String end, String note, String replyToMessageId, String subject, String body) {}

    /**
     * @param params the template's variables: language, today, now, eventsRule, repliesRule
     * @param data   the block of mail, calendar and routine lines, already wrapped
     * @throws RuntimeException whatever the call raises, or when it ran out of time. The caller
     *                          treats that as a pass that could not run
     */
    public Payload decide(Map<String, Object> params, String data) {
        Map<String, String> logContext = MDC.getCopyOfContextMap();
        Future<Payload> future = attempts.submit(() -> {
            if (logContext != null) {
                MDC.setContextMap(logContext);
            }
            try {
                return chatClient.prompt()
                        .system(s -> {
                            s.text(template);
                            params.forEach(s::param);
                        })
                        .user("Decide whether anything here is worth a note.\n" + data)
                        .call()
                        .entity(Payload.class);
            } finally {
                MDC.clear();
            }
        });
        Instant deadline = Instant.now().plus(budget);
        try {
            return future.get(Math.max(0, Duration.between(Instant.now(), deadline).toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("No answer within the pass budget");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the pass");
        }
    }
}
