package beyou.beyouapp.backend.notification.push;

import static beyou.beyouapp.backend.domain.connections.ConnectionLevel.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi.Payload;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassAi.Proposal;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassService;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassService.Outcome;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import beyou.beyouapp.backend.integration.connections.ConnectionsITBase;
import beyou.beyouapp.backend.notification.push.fake.FakePushSender;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserExportService;

/**
 * Phone notifications for the assistant, against the in-memory Firebase: which phone belongs
 * to which account, what a note and a waiting proposal put on a phone, how often, and what
 * the words never carry.
 */
class PushIT extends ConnectionsITBase {

    private static final LocalDate IN_THREE_DAYS = LocalDate.now(ZoneOffset.UTC).plusDays(3);

    @Autowired private PushService push;
    @Autowired private FakePushSender phones;
    @Autowired private AgentPassService pass;
    @Autowired private UserExportService export;
    @Autowired private MockMvc mockMvc;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void noPhones() {
        phones.reset();
    }

    @AfterEach
    void backToNow() {
        push.setClock(Clock.systemUTC());
        phones.reset();
    }

    private static String token() {
        return "fcm-" + UUID.randomUUID();
    }

    private void minutesLater(long minutes) {
        push.setClock(Clock.fixed(Instant.now().plus(Duration.ofMinutes(minutes)), ZoneOffset.UTC));
    }

    private ApprovalDTO aProposal(User owner, String title) {
        return approvals.queueTask(owner, title, IN_THREE_DAYS, LocalTime.of(9, 30), null, "You asked for it",
                ApprovalOrigin.CHAT, null).approval();
    }

    private Timestamp pushSentAt(ApprovalDTO approval) {
        return jdbc.queryForObject("SELECT push_sent_at FROM agent_approvals WHERE id = ?", Timestamp.class,
                approval.id());
    }

    private static void assertInvalid(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorKey()).isEqualTo(ErrorKey.INVALID_REQUEST));
    }

    // ---- which phone belongs to whom ----

    @Test
    @DisplayName("a phone registers once however often it says so, and the export names it without its token")
    void aPhoneRegisters() {
        String phone = token();

        push.register(user, phone, PushPlatform.ANDROID);
        push.register(user, phone, PushPlatform.ANDROID);

        assertThat(count("push_devices", user)).isEqualTo(1);
        Map<String, Object> file = export.exportUserData();
        assertThat(file.get("pushDevices")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .hasSize(1);
        assertThat(file.get("pushDevices").toString()).contains("ANDROID").doesNotContain(phone);
    }

    @Test
    @DisplayName("a phone that signs in to another account takes its token along")
    void aTokenMovesWithThePhone() {
        User second = account("en");
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);

        push.register(second, phone, PushPlatform.ANDROID);

        assertThat(count("push_devices", user)).isZero();
        assertThat(count("push_devices", second)).isEqualTo(1);
    }

    @Test
    @DisplayName("an account keeps five phones, and the one seen longest ago makes room for a sixth")
    void fivePhones() {
        String first = token();
        push.register(user, first, PushPlatform.ANDROID);
        for (int i = 1; i <= PushDevice.MAX_PER_ACCOUNT; i++) {
            minutesLater(i);
            push.register(user, token(), PushPlatform.ANDROID);
        }

        assertThat(count("push_devices", user)).isEqualTo(PushDevice.MAX_PER_ACCOUNT);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_devices WHERE token = ?", Long.class, first))
                .isZero();
    }

    @Test
    @DisplayName("a phone forgets its own token and cannot forget somebody else's")
    void forgetting() {
        User second = account("en");
        String mine = token();
        String theirs = token();
        push.register(user, mine, PushPlatform.ANDROID);
        push.register(second, theirs, PushPlatform.ANDROID);

        push.forget(user, theirs);
        push.forget(user, mine);
        push.forget(user, mine);

        assertThat(count("push_devices", user)).isZero();
        assertThat(count("push_devices", second)).isEqualTo(1);
    }

    @Test
    @DisplayName("what cannot be a token is refused")
    void notAToken() {
        assertInvalid(() -> push.register(user, "  ", PushPlatform.ANDROID));
        assertInvalid(() -> push.register(user, "two words", PushPlatform.ANDROID));
        assertInvalid(() -> push.register(user, "x".repeat(PushDevice.TOKEN_MAX + 1), PushPlatform.ANDROID));
        assertInvalid(() -> push.register(user, token(), null));
        assertThat(count("push_devices", user)).isZero();
    }

    // ---- the note ----

    private void theModelWrites(String message, String... tasks) {
        List<Proposal> proposals = java.util.Arrays.stream(tasks)
                .map(title -> new Proposal("BEYOU_TASK", title, "A mail implies it", IN_THREE_DAYS.toString(), "09:30",
                        null, null, null, null, null, null))
                .toList();
        when(passAi.decide(any(), anyString())).thenReturn(new Payload(false, message, proposals));
    }

    @Test
    @DisplayName("the morning's note reaches the phone in fixed words, and its proposals are not reminded of again")
    void aNote() {
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        connect(user, READ, READ);
        theModelWrites("Ana asked to move Thursday's call " + tag, "Reply to Ana " + tag);

        assertThat(pass.run(user, false)).isEqualTo(Outcome.POSTED);

        List<PushSender.Message> got = phones.sentTo(phone);
        assertThat(got).hasSize(1);
        PushSender.Message message = got.get(0);
        assertThat(message.title()).isEqualTo("Beyou");
        assertThat(message.body()).isEqualTo("The assistant left you a note, and 1 thing is waiting for your OK.");
        assertThat(message.channel()).isEqualTo(PushService.CHANNEL);
        assertThat(message.data()).containsEntry("kind", "ASSISTANT_NOTE").containsKey("chatId");
        // Nothing the assistant read or wrote rides along.
        assertThat(message.body() + message.data()).doesNotContain(tag).doesNotContain("Ana");

        ApprovalDTO queued = approvals.list(user.getId()).pending().get(0);
        assertThat(pushSentAt(queued)).isNotNull();
        minutesLater(60 * 24);
        assertThat(push.remind()).isZero();
        assertThat(phones.sentTo(phone)).hasSize(1);
    }

    @Test
    @DisplayName("a note with nothing to approve says only that, in the account's language")
    void aNoteInPortuguese() {
        User ana = account("pt");
        String phone = token();
        push.register(ana, phone, PushPlatform.ANDROID);
        connect(ana, READ, READ);
        theModelWrites("Nada urgente hoje " + tag);

        assertThat(pass.run(ana, false)).isEqualTo(Outcome.POSTED);

        assertThat(phones.sentTo(phone)).singleElement()
                .satisfies(message -> assertThat(message.body()).isEqualTo("O assistente deixou um recado para você."));
    }

    @Test
    @DisplayName("a check the person started themselves notifies nobody")
    void runNowIsQuiet() {
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        connect(user, READ, READ);
        theModelWrites("Ana asked to move Thursday's call " + tag, "Reply to Ana " + tag);

        assertThat(pass.run(user, true)).isEqualTo(Outcome.POSTED);

        assertThat(phones.sentTo(phone)).isEmpty();
        assertThat(pushSentAt(approvals.list(user.getId()).pending().get(0))).isNull();
    }

    // ---- proposals that wait ----

    @Test
    @DisplayName("a proposal is given a quarter of an hour to be answered in the chat, then the phone is told once")
    void aWaitingProposal() {
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        ApprovalDTO waiting = aProposal(user, "Dentist " + tag);

        minutesLater(10);
        assertThat(push.remind()).isZero();
        assertThat(phones.sentTo(phone)).isEmpty();

        minutesLater(16);
        assertThat(push.remind()).isEqualTo(1);
        assertThat(phones.sentTo(phone)).singleElement().satisfies(message -> {
            assertThat(message.body()).isEqualTo("1 thing from the assistant is waiting for your OK.");
            assertThat(message.data()).containsExactly(Map.entry("kind", "APPROVALS_WAITING"));
            assertThat(message.body()).doesNotContain(tag);
        });
        assertThat(pushSentAt(waiting)).isNotNull();

        minutesLater(60 * 24);
        assertThat(push.remind()).isZero();
        assertThat(phones.sentTo(phone)).hasSize(1);
    }

    @Test
    @DisplayName("two reminders to one account are three hours apart, and the later one counts everything that waits")
    void aPause() {
        User ana = account("pt");
        String phone = token();
        push.register(ana, phone, PushPlatform.ANDROID);
        aProposal(ana, "Dentista " + tag);
        minutesLater(16);
        assertThat(push.remind()).isEqualTo(1);

        aProposal(ana, "Mercado " + tag);
        minutesLater(16 + 60);
        assertThat(push.remind()).isZero();

        minutesLater(16 + 181);
        assertThat(push.remind()).isEqualTo(1);
        assertThat(phones.sentTo(phone)).extracting(PushSender.Message::body).containsExactly(
                "1 coisa do assistente está esperando o seu OK.",
                "2 coisas do assistente estão esperando o seu OK.");
    }

    @Test
    @DisplayName("a proposal answered in time is never mentioned")
    void answeredInTime() {
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        ApprovalDTO answered = aProposal(user, "Dentist " + tag);
        approvals.reject(user.getId(), answered.id());

        minutesLater(16);

        assertThat(push.remind()).isZero();
        assertThat(phones.sentTo(phone)).isEmpty();
    }

    @Test
    @DisplayName("an account with no phone keeps its proposals unmarked, so a phone that registers later hears of them")
    void noPhoneYet() {
        ApprovalDTO waiting = aProposal(user, "Dentist " + tag);
        minutesLater(16);

        assertThat(push.remind()).isZero();
        assertThat(pushSentAt(waiting)).isNull();

        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        assertThat(push.remind()).isEqualTo(1);
        assertThat(phones.sentTo(phone)).hasSize(1);
    }

    @Test
    @DisplayName("a token Firebase calls gone is deleted, and one it merely failed on is kept")
    void goneAndFailed() {
        String removed = token();
        push.register(user, removed, PushPlatform.ANDROID);
        aProposal(user, "Dentist " + tag);
        minutesLater(16);
        phones.retire(removed);

        assertThat(push.remind()).isZero();
        assertThat(count("push_devices", user)).isZero();

        User second = account("en");
        String kept = token();
        push.register(second, kept, PushPlatform.ANDROID);
        aProposal(second, "Market " + tag);
        phones.setFailing(true);

        assertThat(push.remind()).isZero();
        assertThat(count("push_devices", second)).isEqualTo(1);
    }

    @Test
    @DisplayName("a server with no Firebase key sends nothing and marks nothing")
    void noKey() {
        String phone = token();
        push.register(user, phone, PushPlatform.ANDROID);
        ApprovalDTO waiting = aProposal(user, "Dentist " + tag);
        minutesLater(16);
        phones.setAvailable(false);

        assertThat(push.available()).isFalse();
        assertThat(push.remind()).isZero();
        push.noteWritten(user, UUID.randomUUID(), List.of(waiting.id()));

        assertThat(pushSentAt(waiting)).isNull();
        phones.setAvailable(true);
        assertThat(phones.sentTo(phone)).isEmpty();
    }

    // ---- the routes ----

    @Test
    @DisplayName("the three routes: is there push here, this is my token, forget my token")
    void theRoutes() throws Exception {
        String phone = token();

        mockMvc.perform(get("/notification/push"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true));

        mockMvc.perform(put("/notification/push/device").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + phone + "\",\"platform\":\"ANDROID\"}"))
                .andExpect(status().isNoContent());
        assertThat(count("push_devices", user)).isEqualTo(1);

        mockMvc.perform(put("/notification/push/device").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"\",\"platform\":\"ANDROID\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/notification/push/device").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token() + "\",\"platform\":\"WINDOWS\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/notification/push/device/forget").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + phone + "\"}"))
                .andExpect(status().isNoContent());
        assertThat(count("push_devices", user)).isZero();
    }
}
