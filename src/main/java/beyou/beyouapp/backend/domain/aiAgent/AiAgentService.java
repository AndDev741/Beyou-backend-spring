package beyou.beyouapp.backend.domain.aiAgent;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import beyou.beyouapp.backend.domain.aiAgent.AiIconCatalog;
import beyou.beyouapp.backend.domain.aiAgent.chat.AgentMessageService;
import beyou.beyouapp.backend.domain.aiAgent.chat.Chat;
import beyou.beyouapp.backend.domain.aiAgent.chat.ChatService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainNotes;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainStore;
import beyou.beyouapp.backend.domain.aiAgent.chat.dto.AgentMessageDTO;
import beyou.beyouapp.backend.domain.aiAgent.chat.dto.AgentSegment;
import beyou.beyouapp.backend.domain.aiAgent.llm.LlmErrors;
import beyou.beyouapp.backend.domain.aiAgent.dto.AgentEvent;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserLanguage;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

@Service
@Slf4j
public class AiAgentService {

    /** SSE comment sent on this cadence keeps idle connections alive through
     *  proxies while the agent thinks or runs a slow tool. */
    private static final long HEARTBEAT_SECONDS = 15;

    /**
     * How long one turn may take end to end, tool rounds included. Public because
     * {@code LlmConfig} sizes the upstream call cap just under it — an upstream call
     * allowed to outlive this one dies without anyone left to hear it.
     */
    public static final Duration STREAM_TIMEOUT = Duration.ofMinutes(5);

    /** Concurrent live streams per user (two tabs = 2). Caps LLM cost/resource abuse. */
    private static final int MAX_CONCURRENT_STREAMS_PER_USER = 2;

    /**
     * Error keys the stream sends to the client. They are i18n keys, so every one of
     * them needs a translation in packages/i18n — which is exactly what went wrong
     * before: the stream used to report {@code error.getClass().getSimpleName()}, so a
     * provider running out of quota reached the user as the words
     * "NonTransientAiException", matched no translation, and rendered as the same
     * "unexpected error" as a genuine crash. The class name is still in the log line
     * above, which is where it was ever useful.
     */
    private static final String ERROR_QUOTA_EXHAUSTED = "AI_QUOTA_EXHAUSTED";
    private static final String ERROR_STREAM_FAILED = "AI_STREAM_FAILED";

    private final ChatClient chatClient;
    private final ChatService chatService;
    private final AgentMessageService agentMessageService;
    private final SecondBrainStore secondBrainStore;
    private final SecondBrainNotes secondBrainNotes;
    private final SecondBrainService secondBrainService;
    private final GoogleConnectionService connections;
    private final BefreeConnectionService befree;
    private final NotionConnectionService notion;
    private final Object[] toolCallbacks;
    /** The same, plus the three beFree tools: for the turns of an account that has beFree switched on. */
    private final Object[] toolCallbacksWithBefree;
    /** The same, plus the three Notion tools: for the turns of an account that has Notion switched on. */
    private final Object[] toolCallbacksWithNotion;
    /** With both apps switched on. */
    private final Object[] toolCallbacksWithBefreeAndNotion;
    private final Resource systemTemplate;

    // emitter.send() is BLOCKING: a stalled client applies TCP backpressure and
    // holds its scheduler thread until the emitter times out. A pool bounds the
    // blast radius (one stalled client can't starve every other stream's ping);
    // combined with the per-user stream cap, total concurrent streams are bounded.
    private final ScheduledExecutorService heartbeatScheduler =
            Executors.newScheduledThreadPool(Math.max(4, Runtime.getRuntime().availableProcessors()), runnable -> {
                Thread thread = new Thread(runnable, "agent-sse-heartbeat");
                thread.setDaemon(true);
                return thread;
            });

    // Per-user count of in-flight streams. Entries are tiny and bounded by the
    // active-user set, so they're left in place rather than pruned on zero.
    private final ConcurrentMap<UUID, AtomicInteger> activeStreams = new ConcurrentHashMap<>();

    public AiAgentService(ChatModel chatModel,
            ChatMemory chatMemory,
            ChatService chatService,
            AgentMessageService agentMessageService,
            SecondBrainStore secondBrainStore,
            SecondBrainNotes secondBrainNotes,
            SecondBrainService secondBrainService,
            Tools tools,
            ConnectionTools connectionTools,
            BefreeTools befreeTools,
            NotionTools notionTools,
            GoogleConnectionService connections,
            BefreeConnectionService befree,
            NotionConnectionService notion,
            MeterRegistry meterRegistry,
            @Value("classpath:/prompts/aiAgent.st") Resource systemTemplate,
            @Value("${ai.agent.tool-choice:}") String toolChoice) {
        this.chatService = chatService;
        this.agentMessageService = agentMessageService;
        this.secondBrainStore = secondBrainStore;
        this.secondBrainNotes = secondBrainNotes;
        this.secondBrainService = secondBrainService;
        this.connections = connections;
        this.befree = befree;
        this.notion = notion;
        this.toolCallbacks = metered(meterRegistry, tools, connectionTools);
        this.toolCallbacksWithBefree = metered(meterRegistry, tools, connectionTools, befreeTools);
        this.toolCallbacksWithNotion = metered(meterRegistry, tools, connectionTools, notionTools);
        this.toolCallbacksWithBefreeAndNotion = metered(meterRegistry, tools, connectionTools, befreeTools, notionTools);
        this.systemTemplate = systemTemplate;
        this.chatClient = agentClient(chatModel, chatMemory, toolChoice);
    }

    private static Object[] metered(MeterRegistry meterRegistry, Object... beans) {
        return Arrays.stream(ToolCallbacks.from(beans))
                .map(callback -> (Object) new MeteredToolCallback(callback, meterRegistry))
                .toArray();
    }

    private Object[] toolsFor(boolean withBefree, boolean withNotion) {
        if (withBefree && withNotion) {
            return toolCallbacksWithBefreeAndNotion;
        }
        if (withBefree) {
            return toolCallbacksWithBefree;
        }
        return withNotion ? toolCallbacksWithNotion : toolCallbacks;
    }

    /**
     * The agent's client, carrying the {@code tool_choice} sent with every agent turn. Blank
     * (the default) leaves the provider on {@code auto}, where answering without calling a
     * tool is a legal move — which is how a turn once told a user their goal was updated
     * without ever attempting the write. {@code required} removes that move.
     *
     * <p>Off by default because {@code required} forces a tool call on *every* message,
     * including "thanks", and the model picks which tool. With 93 registered tools (every
     * {@code @Tool} method of {@link Tools} and {@link ConnectionTools}; {@code AgentToolCountTest}
     * fails when this number goes stale) the likely pick for an ambiguous message is a read, but it is the model's
     * choice, not ours. Enable it deliberately and watch what the agent reaches for. An account
     * that has beFree switched on is given the three tools of {@link BefreeTools} on top of those,
     * and one that has Notion switched on the three tools of {@link NotionTools}.
     *
     * <p>Set on this client only. The other AI features share the same model and send no
     * tools, and an OpenAI-compatible endpoint may refuse {@code tool_choice} without them.
     */
    static ChatClient agentClient(ChatModel chatModel, ChatMemory chatMemory, String toolChoice) {
        ChatClient.Builder builder = ChatClient.builder(chatModel)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build());
        if (toolChoice != null && !toolChoice.isBlank()) {
            // Combined onto the model's own options for every prompt, so the model id
            // set in LlmConfig stays and only tool_choice is added.
            builder.defaultOptions(OpenAiChatOptions.builder().toolChoice(toolChoice));
        }
        return builder.build();
    }

    public SseEmitter streamMessage(UUID chatId, String userInput, UUID userId, String currentPage,
            String selectedItemGroupId) {
        Chat chat = chatService.getChat(chatId, userId);

        // Per-user concurrency cap: reject a new stream cleanly (one parseable
        // error event) instead of opening an unbounded number of LLM calls.
        AtomicInteger userStreams = activeStreams.computeIfAbsent(userId, k -> new AtomicInteger());
        if (userStreams.incrementAndGet() > MAX_CONCURRENT_STREAMS_PER_USER) {
            userStreams.decrementAndGet();
            SseEmitter rejected = new SseEmitter(5_000L);
            try {
                AgentEvent event = AgentEvent.error("TOO_MANY_STREAMS");
                rejected.send(SseEmitter.event().name(event.type()).data(event.data(), MediaType.APPLICATION_JSON));
            } catch (IOException ignored) {
                // client already gone — nothing to deliver
            }
            rejected.complete();
            return rejected;
        }

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());

        // The heartbeat thread and the reactor thread both write to this one
        // emitter — serialize every write so events never interleave mid-frame.
        Object streamLock = new Object();

        // Every event flows through here in causal order (tokens from the Flux,
        // tools from MeteredToolCallback). The builder observes FIRST, so a
        // dead client (send throwing) never costs us the persisted transcript.
        AgentTurnBuilder turn = new AgentTurnBuilder();
        Consumer<AgentEvent> send = event -> {
            turn.observe(event);
            synchronized (streamLock) {
                try {
                    emitter.send(SseEmitter.event()
                            .name(event.type())
                            .data(event.data(), MediaType.APPLICATION_JSON));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };

        UUID focusItem = parseFocusItem(selectedItemGroupId);
        Map<String, Object> toolContext = toolContext(userId, chatId, currentPage, focusItem);
        toolContext.put(MeteredToolCallback.EVENTS_KEY, send);
        // One per turn: once this turn reads mail or Google Calendar, the tools that edit or
        // delete are held back until the person's next message.
        toolContext.put(OutsideContentGuard.KEY, new OutsideContentGuard());
        Flux<String> tokens = buildPrompt(chat, userInput, currentPage, focusItem, toolContext)
                .stream()
                .content();

        Disposable subscription = tokens.subscribe(
                token -> send.accept(AgentEvent.token(token)),
                error -> {
                    log.error("Error on agent stream subscription -> {}", error.getMessage(), error);
                    // Tool side-effects already committed; persist the partial turn
                    // (if anything streamed) so history isn't lost, THEN report error.
                    persistTurnSafely(chatId, userInput, turn.build());
                    try {
                        send.accept(AgentEvent.error(LlmErrors.isRateLimit(error)
                                ? ERROR_QUOTA_EXHAUSTED
                                : ERROR_STREAM_FAILED));
                    } catch (RuntimeException e) {
                        log.error("Error trying to emit error... {}", e.getClass().getSimpleName(), e);
                    } finally {
                        emitter.complete();
                        chatService.touch(chatId, userId);
                    }
                },
                () -> {
                    List<AgentSegment> segments = turn.build();
                    // Persist FIRST: only emit done if the transcript is safe.
                    // If persistence fails, the client must learn it failed rather
                    // than get a clean close with committed tool side-effects but
                    // no chat record — so emit an error event instead of done.
                    boolean persisted = persistTurnSafely(chatId, userInput, segments);
                    try {
                        send.accept(persisted
                                ? AgentEvent.done(segments)
                                : AgentEvent.error("TRANSCRIPT_PERSIST_FAILED"));
                    } catch (RuntimeException e) {
                        log.error("Error trying to emit complete... {}", e.getClass().getSimpleName(), e);
                    } finally {
                        emitter.complete();
                        // Blocking JPA call on the netty event loop — fine at
                        // our volume, move to publishOn(Schedulers.boundedElastic()) if
                        // stream latency ever spikes.
                        chatService.touch(chatId, userId);
                    }
                });

        // Heartbeat: also the ONLY dead-client detector during quiet pauses
        // (no token send to fail on) — its failure aborts the stream.
        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(() -> {
            synchronized (streamLock) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    emitter.complete(); // -> onCompletion cancels heartbeat + disposes
                }
            }
        }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);

        // onCompletion fires exactly once for any terminal state (complete,
        // error, timeout), so the stream slot is always released.
        Runnable cleanup = () -> {
            heartbeat.cancel(false);
            subscription.dispose();
            userStreams.decrementAndGet();
        };
        emitter.onTimeout(cleanup);
        emitter.onCompletion(cleanup);

        return emitter;
    }

    /** What every tool sees. currentPage is optional client info (Map.of rejects nulls). */
    private Map<String, Object> toolContext(UUID userId, UUID chatId, String currentPage, UUID selectedItemGroupId) {
        Map<String, Object> context = new HashMap<>();
        context.put("userId", userId);
        context.put("chatId", chatId);
        if (currentPage != null && !currentPage.isBlank()) {
            context.put("currentPage", currentPage);
        }
        if (selectedItemGroupId != null) {
            context.put("selectedItemGroupId", selectedItemGroupId);
        }
        return context;
    }

    /**
     * The Focus Mode entry the client says is open, or null.
     *
     * <p>Dropped rather than refused when it is not an id: the field is filled from whatever the
     * client is rendering, and an empty or stale value must not stop the message being sent. See
     * {@code AiAgentRequest}.
     */
    private UUID parseFocusItem(String selectedItemGroupId) {
        if (selectedItemGroupId == null || selectedItemGroupId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(selectedItemGroupId.trim());
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring a selectedItemGroupId that is not a UUID");
            return null;
        }
    }

    /** Persist a turn without letting a DB failure escape; returns whether it stuck.
     *  Empty segments (nothing streamed before an early error) are skipped. */
    private boolean persistTurnSafely(UUID chatId, String userInput, List<AgentSegment> segments) {
        if (segments.isEmpty()) return false;
        try {
            agentMessageService.recordTurn(chatId, userInput, segments);
            return true;
        } catch (RuntimeException e) {
            log.error("Failed to persist agent transcript for chat {}", chatId, e);
            return false;
        }
    }

    /**
     * The user's own day, weekday and clock, e.g. "2026-11-20 (Friday), 14:05". The weekday and the
     * time are there for the calendar tools: "on Friday" and "in two hours" have to land on a real
     * date and time, and a model left to work out a weekday from a bare date gets it wrong often
     * enough to put a reminder on the wrong day.
     */
    static String promptNow(User user) {
        ZonedDateTime now = ZonedDateTime.now(UserDateResolver.zoneOf(user));
        return now.toLocalDate() + " (" + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                + "), " + now.toLocalTime().truncatedTo(ChronoUnit.MINUTES);
    }

    private ChatClient.ChatClientRequestSpec buildPrompt(Chat chat, String userInput, String currentPage,
            UUID selectedItemGroupId, Map<String, Object> toolContext) {
        User user = chat.getUser();
        return this.chatClient.prompt()
            .system(s -> s.text(systemTemplate)
                .param("language", UserLanguage.forPrompt(user))
                .param("iconCatalog", AiIconCatalog.promptCatalog())
                // The hidden note from before the memory existed. It rides until the person has
                // kept or discarded every sentence on the Second Brain page; nothing writes it now.
                .param("userContext", orNone(user.getUserContext()))
                .param("userChatContext", orNone(chat.getUserContextInChat()))
                // Read on every turn and not cached: the person edits these lines on the
                // Second Brain page and expects the next message to know.
                .param("secondBrainProfile", orNone(secondBrainStore.profileForChat(user.getId())))
                // One more line under the profile when the person set an intention for this
                // week, and an empty string when they did not: there is nothing to say about
                // an intention nobody made.
                .param("secondBrainIntention", secondBrainService.intentionForChat(user))
                // Names only. A thing's notes reach the chat when the model reads them with
                // readItemNotes, so only the conversations that need them pay for them.
                .param("memorySubjects", orNone(secondBrainNotes.subjectsForChat(user.getId())))
                // What is connected outside Beyou and how far the person lets it go. Read on
                // every turn: they change it on the page and expect the next message to know.
                // The beFree and Notion lines follow for the accounts that are shown them, and
                // nothing for the rest.
                .param("connectedApps", connections.describeForPrompt(user.getId()) + befree.describeForPrompt(user)
                        + notion.describeForPrompt(user))
                .param("currentPage", orNone(currentPage))
                .param("focusItem", orNone(selectedItemGroupId == null ? null : selectedItemGroupId.toString()))
                .param("today", promptNow(user)))
            .user(userInput)
            .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, chat.getId().toString()))
            // The tools of beFree and of Notion ride only on the turns of an account that
            // connected the app and left it on. Nobody else's model is told they exist.
            .tools(toolsFor(befree.usableBy(user), notion.usableBy(user)))
            .toolContext(toolContext);
    }

    /** Full display transcript, oldest first (ownership checked here). */
    public List<AgentMessageDTO> getMessages(UUID chatId, UUID userId) {
        chatService.getChat(chatId, userId);
        return agentMessageService.getMessages(chatId);
    }

    private String orNone(String value) {
        return value == null || value.isBlank() ? "(none yet)" : value;
    }
}
