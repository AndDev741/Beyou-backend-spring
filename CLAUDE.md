# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Run Commands

```bash
./mvnw spring-boot:run                    # Run on port 8099 (embedded Tomcat)
./mvnw test                               # Run all tests
./mvnw test -Dtest=ClassName              # Run single test class
./mvnw test -Dtest=ClassName#methodName   # Run single test method
./mvnw package -DskipTests                # Build JAR without tests
```

Tests use the `test` profile (`application-test.yml`) against a singleton Testcontainers PostgreSQL 15 owned by `AbstractIntegrationTest`, with Flyway migrating it and `ddl-auto: validate`, so every integration test doubles as a schema-drift check. Controller tests use `@SpringBootTest` + `@AutoConfigureMockMvc(addFilters = false)` + `@ActiveProfiles("test")` with `@MockitoBean` for service layer mocking.

E2E tests (Playwright, in `../Beyou-e2e-tests/`) run against a real backend booted with `SPRING_PROFILES_ACTIVE=e2e` and a dedicated `beyou_e2e` Postgres database. `E2eSafetyCheck` refuses to start the backend in the `e2e` profile unless the JDBC URL contains `e2e` or `test`, so a misconfigured override can't silently pollute dev data (the e2e profile boots via Flyway migrate + Hibernate `validate`, the same schema path as prod).

Surefire is configured with special JVM args for Mockito (`-Dmockito.mock-maker=mock-maker-subclass`, `-XX:+EnableDynamicAgentLoading`).

## Architecture

**Java 25, Spring Boot 4.1, embedded Tomcat** (the `spring-boot-starter-webmvc` default), Spring AI 2, Jackson 3, virtual threads enabled, Lombok throughout, PostgreSQL in production (port 5490), Testcontainers Postgres 15 for integration tests, Postgres `beyou_e2e` for E2E.

### Package Structure

Base package: `beyou.beyouapp.backend`

| Package | Purpose |
|---------|---------|
| `controllers/` | REST controllers. Domain controllers at root, docs controllers under `controllers/docs/` |
| `domain/category/` | Category entity with XP leveling, `XpByLevel` lookup table |
| `domain/habit/` | Habit entity, linked to categories via `@ManyToMany` |
| `domain/task/` | Task entity, linked to categories via `@ManyToMany` |
| `domain/goal/` | Goal entity with status (`GoalStatus`) and term (`GoalTerm`) enums |
| `domain/routine/` | Polymorphic routine system (see below) |
| `domain/calendar/` | Calendar tasks (`CalendarTask`, table `calendar_tasks`, V40), the range overview (`CalendarOverviewBuilder`), the one reminder-instant function (`CalendarReminderTime`) and the reminder mail pass (`CalendarReminderEmailScheduler` + `CalendarReminderEmailService`) |
| `domain/quicknote/` | The Ideas board (`QuickNote`, table `quick_notes`, V42): post-it notes with a spot (x, y) and a stacking order (z), the grid rules in `QuickNotePlacement` (first free cell, tidy by colour), archive, and conversion to a task under a row lock. Uncached; 200 active notes per account |
| `domain/secondbrain/` | The Second Brain page (see below): profile lines, questions, memory notes, the overview, the weekly review, patterns, drift and the daily coach pass. Tables `second_brain_*` (V45, V47, V49). Uncached |
| `domain/common/` | Shared: `XpProgress` (embeddable), `XpCalculatorService`, `RefreshUiDtoBuilder`, DTOs for UI refresh |
| `security/` | JWT auth (`TokenService`, `SecurityFilter`), refresh tokens, password reset, `AuthenticatedUser` helper, `DocsImportSecretFilter`, `E2eSafetyCheck` |
| `user/` | `User` entity (implements `UserDetails`), `UserService`, Google OAuth |
| `exceptions/` | `GlobalExceptionHandler` (`@ControllerAdvice`), `BusinessException` + `ErrorKey` enum for domain errors |
| `docs/` | Docs import system: architecture, api, project, blog, search — pulls markdown from GitHub repo |
| `seed/` | Removed in the Flyway cutover — startup reference data (`XpByLevel`) is now seeded by `db/migration/R__seed_xp_by_level.sql` |
| `AOP/` | Aspect-based logging for controllers and service methods |
| `notification/` | `EmailService` (every mail, calendar reminder included), `engagement/` (the nudge pass), `preferences/` (engagement switch, unsubscribe token, calendar reminder settings via `ReminderSettings`, and the opt-in Second Brain mail switch `second_brain_email`) |
| `monitoring/` | User-id MDC filter, activity tracking, and the job heartbeats (`SnapshotJobHeartbeat`, `NudgeJobHeartbeat`, `ReminderJobHeartbeat`, `SecondBrainCoachHeartbeat`, all on `JobHeartbeat`) |

The table predates several packages that also live under `domain/`: mood, focus, notebook, briefing, checkday, xpday, feedback and aiAgent. `ls src/main/java/beyou/beyouapp/backend/domain/` is the source of truth.

### Key Patterns

**XP/Leveling system**: `XpProgress` is an `@Embeddable` used by `User`, `Category`, `Habit`, `Routine`. Level thresholds come from the `XpByLevel` table (seeded at startup). `XpCalculatorService` coordinates XP changes across user + entity + categories in a single transaction (`Propagation.MANDATORY`).

**Routine hierarchy**: `Routine` (abstract, `SINGLE_TABLE` inheritance) -> `DiaryRoutine` -> has `RoutineSection`s -> each section has `HabitGroup`s and `TaskGroup`s (both extend abstract `ItemGroup` with `JOINED` inheritance). `BaseCheck` (also `JOINED`) has child types `HabitGroupCheck` + `TaskGroupCheck`. `CheckItemService` handles check/uncheck/skip logic with XP and constance tracking.

**RefreshUiDTO**: After mutations (check/uncheck habits in routines, complete goals, complete calendar tasks, etc.), the backend returns a `RefreshUiDTO` containing updated XP/level data for user, categories, habits, and the checked item — so the frontend can update all affected UI in one response. (Note: untyped on the frontend side — silent break risk on field renames.)

**LLM endpoint** (the fallback chain was removed 2026-11-13): the assistant, onboarding, the study notebook and the briefing prose share one `ChatModel` bean, built in `domain/aiAgent/llm/LlmConfig` from `ai.llm.{base-url,api-key,model}` (`LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL`). Any OpenAI-compatible server works. Choosing a provider, falling back and cooling one down all happen in the gateway behind that URL (an OmniRoute combo in prod), so the backend holds no provider list. `FallbackChatModel`, `ai.llm-chain.*`, the prod blocklist, the `agent_message.provider` column (dropped by V44) and the DeepSeek starter are gone. With the three values unset (the default; `test` pins them empty) the app still boots: `LlmConfig.UnconfiguredChatModel` fails every call in process and each feature answers its own "unavailable". `spring.ai.model.chat: none` stops the OpenAI starter from auto-configuring a chat model, and a noop `spring.ai.openai.api-key` keeps the starter's other modality autoconfigs booting. The model is a manual `OpenAiChatModel` over a hand-assembled `ClientOptions` + `SpringAiOpenAiHttpClient` (one `OpenAIClientImpl` plus its `.async()`: call() is sync, stream() is async) with `maxRetries(0)`, since the gateway already retries. HTTP timeouts are set field by field (`LlmConfig.agentTimeout()`: connect 10s, read 120s, write 30s, whole-call `AiAgentService.STREAM_TIMEOUT` minus 10s), and that is the reason the client is not built through `OpenAiSetup`: it takes ONE `Duration` and the SDK's `Timeout` derives every unset field from `request`, so a value meant as a read timeout also becomes OkHttp's `callTimeout`. That collapse capped every streamed answer at 120s and killed it mid-sentence (`StreamResetException: stream was reset: CANCEL` inside `OpenAIIoException: Stream failed`); raising the `SseEmitter` budget alone did nothing. Read timeout is the stall detector and must stay below the whole-call cap, which must stay below the SSE budget, guarded by `LlmConfigTest.streamingTimeouts_stayOrderedAndDistinct`. `ai.agent.tool-choice` is set in `AiAgentService.agentClient` as a ChatClient default option (`OpenAiChatOptions.toolChoice`); the ChatClient combines it onto the model's `getOptions()` for every prompt, so the model id survives (`AgentClientToolChoiceTest`). Only the agent's client carries it, because the other features send no tools. `LlmErrors.isRateLimit` picks `AI_QUOTA_EXHAUSTED` over `AI_STREAM_FAILED` for the agent stream. Spring AI 2.0 runs the tool loop in the ChatClient's `ToolCallingAdvisor`, above the model. Metrics: the custom `beyou.ai.llm.*` counters went with the chain; Spring AI's `gen_ai_*` metrics still cover calls, errors, latency and tokens, and which upstream provider answered is in the gateway's own logs. The standalone AI routine generation feature was REMOVED 2026-07-19 (`domain/ai/` deleted, `AiIconCatalog` moved to `domain/aiAgent/`): the agent chat covers routine creation via tools.

**AI personalized onboarding** (2026-07-23, branch `feat/ai-onboarding`): `POST /api/v1/onboarding/suggestions` endpoint in `domain/aiAgent/onboarding/`. Stateless: every request carries the "story so far" in its context; the service calls the shared `ChatModel` via `ChatClient.entity()` per step (no tools, no streaming, no chat memory). Returns typed `OnboardingSuggestions` per `OnboardingStep`. One retry on parse failure, then `BusinessException(ErrorKey.AI_UNAVAILABLE)`. Prompt at `classpath:/prompts/onboarding.st`. Agent-tier rate limit bucket keyed `onboarding:{userId}`.

**Authentication flow**: JWT access token (15min, returned in the `X-Access-Token` response header) + refresh token (15 days, `httpOnly` cookie). `SecurityFilter` validates JWT on every request except public endpoints (`/auth/login`, `/auth/register`, `/auth/refresh`, `/auth/google`, `/auth/apple/mobile`, `/auth/logout`, `/auth/forgot-password`, `/auth/reset-password/**`, `/auth/verify-email`, `/docs/**` except `/docs/admin/**`). `AuthenticatedUser` component extracts the current user from `SecurityContextHolder`. Profile `e2e` auto-verifies emails on registration (`e2e.auto-verify-email: true` in `UserService`).

**Sign in with Apple** (iOS, `user/apple/`): `POST /auth/apple/mobile` takes Apple's identity token, the RAW nonce (the token carries its SHA-256), the optional authorization code and the name Apple hands the device on the first authorization only. `AppleIdTokenVerifier` reuses `OidcIdTokenVerifier.verifySignedToken` (JWKS, iss `https://appleid.apple.com`, aud in `apple.sign-in.audiences` = `APPLE_AUDIENCES`, default `com.beyou.mobile`) and then checks the nonce and reads Apple's boolean-or-string `email_verified`/`is_private_email`. `AppleAccountResolver` mirrors Google's mobile door: the `(iss, sub)` row first, else link by the verified address (refusing an unverified password account with `EMAIL_NOT_VERIFIED`, and a second Apple ID with `FEDERATED_IDENTITY_ISSUER_ALREADY_LINKED`), else create. With `APPLE_TEAM_ID`/`APPLE_KEY_ID`/`APPLE_PRIVATE_KEY` (a Sign in with Apple .p8) set, sign-in exchanges the code for a refresh token kept in `federated_identities.provider_refresh_token` (V46), and `AccountDeletionService.confirm` revokes it after commit via `AppleTokenRevocation` (App Store guideline 5.1.1(v)); without the key both steps are skipped and logged. The token is read as a projection before the delete, never as an entity: a managed `FederatedIdentity` pointing at the deleted user fails the flush.

**Calendar and reminders** (2026-10-11, branch `feat/calendar`): dated one-off tasks, NOT `Task` with a date (a routine task completes only through a routine check, pays streak-aware XP and self-deletes; a calendar task does none of that). `CalendarController` at `/calendar`: `GET /calendar?from&to` (overview, 62 days max inclusive, a missing bound or `to < from` is 400 `CALENDAR_RANGE_INVALID`), `POST/PUT/DELETE /calendar/tasks[/{id}]`, `PUT /calendar/tasks/{id}/complete` (toggle, returns `CalendarTaskCompletionDTO` with a `RefreshUiDTO`), `POST /calendar/tasks/{id}/ack` (notification clicked, idempotent), `GET /calendar/tasks/upcoming` (open, unacknowledged, `notifyAt` in [now-60min, now+24h]; does NOT filter on `reminderWeb`, the client checks it). `time`/`reminderDefaultTime` serialise as `HH:mm`. The reminder instant has ONE home, `CalendarReminderTime.instantOf` (date at time or the owner's default time, minus advance, in the owner's zone; whole days of advance keep wall-clock time across DST): the DTO's `notifyAt`, the upcoming list and the mail job all call it, and no column stores it. XP: `CheckXpCalculator.calculate(PRIORITY_WHEN_UNSET, PRIORITY_WHEN_UNSET, 0)` = 10 via `addXpToUserOnly`, stored in `xp_awarded`, and un-completing removes exactly that. Editing date/time/advance clears `acknowledged_at` and `reminder_email_sent_at` (re-arm). Mail pass every 5 min: `calendar.reminders.email-enabled` (`${CALENDAR_REMINDER_EMAILS_ENABLED:true}`, ON by default unlike `engagement.enabled`), `email-grace-minutes: 60`, `email-max-age-hours: 24`, `daily-cap` (`${CALENDAR_REMINDER_DAILY_CAP:150}`), candidate window UTC today -2..+9 days, verified addresses only, language from `users.language_in_use`, send first then a conditional mark that is skipped when `updated_at` changed during the send. Heartbeat `monitoring.heartbeat.reminder-url` (`${REMINDER_HEARTBEAT_URL:}`). Reminder settings are three columns on `notification_preferences` (`reminder_email`, `reminder_web`, `reminder_default_time` 09:00), independent of `engagement_email`; `PUT /notification/preferences` is partial (null = unchanged). Uncached like mood and the notebook. Rows go with the account through the DB FK `ON DELETE CASCADE`, and the export carries `calendarTasks` plus `profile.reminders`.

**Second Brain** (`domain/secondbrain/`, `SecondBrainController` at `/second-brain`; V45 the page, V47 the memory, V49 the coaching): `GET /second-brain` answers the whole page from `SecondBrainService.overview`. `SecondBrainService` holds no transaction and is the only caller of `SecondBrainAi` (tool-less calls over `secondBrainInsight.st`, `secondBrainQuestions.st`, `secondBrainFacts.st` and `secondBrainReview.st`); every write goes through a short-transaction bean beside it: `SecondBrainStore` (facts, questions, sources, insight), `SecondBrainNotes` (memory) and `SecondBrainReviews` (weekly reviews). No model call happens inside a transaction, and none at all until the person asked for a first overview (`SecondBrainService.aiInUse`; `DELETE /second-brain/insight` deletes the overview and turns that off again). `SecondBrainSignals.read` loads the routine snapshots of the page's whole window once, and `blocks`, `drift`, `promptData` and `reviewData` slice that one read in memory. A source switched off is not queried, and the mood source reads levels only, never the diary text. A week is Monday to Sunday on the account's own calendar (`SecondBrainWeek`, eight closed weeks). `SecondBrainPatterns` (at most 6, eight kinds in `SecondBrainPatternKind`) and `SecondBrainDrift` (at most 3: `GONE_QUIET`, `HABIT_SLIPPING`, `GOAL_BEHIND`) are pure functions with every threshold a named constant; the page, the morning dialog and the assistant are given the same lists. Weekly review (`second_brain_weekly_reviews`, one row per account and `week_start`): `SecondBrainReviewFacts.of` computes the closed week's numbers, the row is inserted with `ON CONFLICT DO NOTHING`, and the model's paragraph (700 chars, null without the AI side or when the call failed) is filled afterwards outside the transaction. The facts are stored as JSON and read back by component name, so a component must not be renamed and one added later has to be nullable. At most 52 reviews per account; the intention (200 chars) can be set on the newest review only (409 `SECOND_BRAIN_REVIEW_CLOSED` on an older one), and a review that is not the caller's answers 404 `SECOND_BRAIN_REVIEW_NOT_FOUND`. Questions: `SecondBrainStore.seed` is the refill's model-free part and runs in this order: promote `WAITING` questions oldest first, the three starter seeds, `DRIFT`, the daily check-in; follow-ups from the model come after. At most 5 open (`SecondBrainQuestion.MAX_OPEN`). A `NEW_THING` question created with no room is stored `WAITING`, a status that never reaches the wire. A `DRIFT` question is asked per slipping habit or goal behind, at most 2 open and not again about the same thing for 21 days (`MAX_OPEN_DRIFT`, `DRIFT_COOL_DOWN`), its wording fixed in en and pt (`SecondBrainQuestionKind`), and its answer always leaves a note on the thing. Deleting a habit, goal or routine deletes its open and waiting questions (`SecondBrainNotes.thingDeleted`, reached through `SecondBrainHooks`). Coach pass: `SecondBrainCoachScheduler` runs hourly at :15 and calls `SecondBrainCoachService.considerAccount` for the timezones where it is `second-brain.coach.local-hour` (8). For an account that uses the page it writes the last closed week's review, asks the drift questions and sends at most one mail, the review first: the review when nobody opened it and its week ended at most 3 days ago, else the open drift questions once one has waited 2 days, 7 days apart from the last drift mail. Mail needs `notification_preferences.second_brain_email` (off by default, no row reads as off) and a verified address; sends are recorded in `notification_sends` (`NudgeKind.SECOND_BRAIN_WEEKLY_REVIEW`, `SECOND_BRAIN_DRIFT`) and share the nudges' daily budget (`EngagementNudgeService.dailyBudgetRemaining`); the drift mail also keeps the nudges' gap between mails (`mailedTooRecently`) and the review mail does not. The unsubscribe link turns the nudges and Second Brain mail off together. `second-brain.coach.enabled` (`SECOND_BRAIN_COACH_ENABLED`, on by default, off in `test` and `e2e`) is a kill switch; with it off the page still writes the review and asks the questions when it is opened. Heartbeat `monitoring.heartbeat.coach-url` (`SECOND_BRAIN_COACH_HEARTBEAT_URL`). Other readers: the briefing's `secondBrain` field (`SecondBrainService.forBriefing`: an unopened review whose week ended at most 7 days ago, and the drift list) makes the dialog `worthShowing` on its own but is never narrated (`worthNarrating`); the assistant has `readSecondBrainWeek` (read only) and the newest intention in its system prompt; only `rememberAboutUser` and `rememberAboutItem` report the `secondBrain` refresh domain (`AgentToolDomains`). `AgentToolCountTest` keeps the tool count written in `AiAgentService` equal to the number of `@Tool` methods in `Tools` (87). The model routes (`/second-brain/questions/refill`, `/questions/{id}/answer`, `/insight/refresh`, `/reviews/write`) share the `second-brain:` rate-limit bucket. The export carries `secondBrain.weeklyReviews` and `profile.secondBrainEmails`; every table goes with the account through `ON DELETE CASCADE`.

**Notebook book reader** (2026-11-29, V48, `domain/notebook/book/`): a book is a PDF source with a stored file (`notebook_sources.file_size` not null), at `{app.upload-dir}/notebook-books/{userId}/{sourceId}.pdf` behind `BookFileStore` (local disk only). Uploads stream to `notebook-books/tmp/` computing size + SHA-256 (`BookUploads`, never `getBytes()`), the row commits, then `AfterCommit` promotes the file and queues `SourceIngestionService.complete` on a ONE-thread book pool (links/text keep the two-thread pool). `complete` is idempotent: no chunks → full read; else only pages after `max(page_number)`, ordinals after `max(ordinal)`, then every NULL embedding; existing chunk ids never change (chat citations point at them). Caps: 60 MB/file, 1 GB/user (409 `NOTEBOOK_BOOK_QUOTA_REACHED`), 2000 pages, 6000 chunks, multipart 61MB/62MB. `GET /notebook/book-files/{id}?exp&sig` is unauthenticated and HMAC-signed (`BookUrlSigner`, `book:{sourceId}:{userId}:{exp}`, hex, 12 h), bypassed in BOTH `SecurityFilter` and `SecurityConfig` (GET only), its own per-IP `book-file:` bucket (900/min), answers Range with 206; a bad link is 403 `NOTEBOOK_BOOK_LINK_EXPIRED` (`GlobalExceptionHandler.FORBIDDEN_KEYS`). CORS exposes Accept-Ranges/Content-Range/Content-Length. `reading_page` is written only by `NotebookSourceRepository.saveReadingPage` (targeted UPDATE; ingestion writes the same row). The book routes look sources up through `NotebookOwnership.source` (someone else's = `NOTEBOOK_SOURCE_NOT_FOUND`) and highlights by id AND owner (404 `NOTEBOOK_HIGHLIGHT_NOT_FOUND`). A chat `passage` pins up to 4 of that book's chunks on pages p, then p-1/p+1, first (`StudyContextBuilder.pinned`), plus the usual 6 retrieved for the question, deduplicated (at most 10 source passages), and is stored on the USER row (`notebook_chat_messages.passage`). `append.bookQuote` adds a `bookQuote` block (`MarkdownBlocks.BOOK_QUOTE_BLOCK_TYPE`), which `BlockText` reads with "{title}, p. N". Files leave the disk on source delete (after commit), account delete (`UserService.purgeFilesAfterCommit`) and the daily `BookOrphanSweep` (page deletes cascade sources in SQL; tmp files older than 1 h). The boot sweep resumes PENDING/READING sources that have a file.

**Docs import**: Protected by `DocsImportSecretFilter` (`X-Docs-Import-Secret` header). Fetches markdown files from a configurable GitHub repo, parses YAML frontmatter, and stores in DB.

**User id in every log line** (2026-08-21): `monitoring/UserContextLogFilter` (plain servlet filter, order 0, i.e. after Spring Security's chain at -100 and before `RateLimitFilter` at 1) puts the authenticated user's id in the MDC for the request, and `logging.pattern.correlation` in `application.yaml` renders it into Boot's default console and file patterns as `[userId=<uuid>]`. No user in scope prints `[userId=anonymous]`, so every line has the same shape for the log shipper (Loki). Two known blanks by construction: `TokenService.validateToken` (logged before the token becomes a user) and the agent SSE stream (async re-dispatch + reactor thread). Locked in by `integration/config/UserIdLogPatternTest` and `unit/monitoring/UserContextLogFilterTest`. Sentry's Logback integration copies the MDC onto breadcrumbs/events, so the id reaches the self-hosted collector too — deliberate, and no user-written content rides along.

**Error handling**: Domain errors use `BusinessException(ErrorKey, message)`. `GlobalExceptionHandler` maps exceptions to `ApiErrorResponse` with structured error keys that the frontend can match for i18n. A `BusinessException` answers 400 unless its key is in `GlobalExceptionHandler.NOT_FOUND_KEYS`, which answers 404 (`CALENDAR_TASK_NOT_FOUND`, `QUICK_NOTE_NOT_FOUND`, `SECOND_BRAIN_FACT_NOT_FOUND`, `SECOND_BRAIN_QUESTION_NOT_FOUND`, `SECOND_BRAIN_NOTE_NOT_FOUND`, `SECOND_BRAIN_OLD_NOTE_LINE_NOT_FOUND`, `SECOND_BRAIN_REVIEW_NOT_FOUND`, `NOTEBOOK_HIGHLIGHT_NOT_FOUND`, `NOTEBOOK_BOOK_FILE_MISSING`), in `CONFLICT_KEYS`, which answers 409 (`QUICK_NOTE_LIMIT_REACHED`, `QUICK_NOTE_ALREADY_CONVERTED`, `SECOND_BRAIN_FACT_LIMIT_REACHED`, `SECOND_BRAIN_QUESTION_CLOSED`, `SECOND_BRAIN_REVIEW_CLOSED`, `NOTEBOOK_BOOK_QUOTA_REACHED`, `NOTEBOOK_HIGHLIGHT_LIMIT_REACHED`), or in `FORBIDDEN_KEYS`, which answers 403 (`NOTEBOOK_BOOK_LINK_EXPIRED`). The older not-found keys stay 400 because both clients were written against that. A new domain puts its not-found key in the set from the start. AOP layer (`ServiceMethodsLogging`, `ControllerLogging`) logs expected client errors at WARN without stack traces — see `isExpectedClientError`.

### Entity Ownership

All domain entities (categories, habits, tasks, goals, routines) belong to a `User` via `@ManyToOne`. Services verify ownership before mutations and reads:
- `CategoryService.getCategory(id, userId)` — throws `CATEGORY_NOT_OWNED`
- `HabitService` — throws `HABIT_NOT_OWNED`
- `DiaryRoutineService.getDiaryRoutineById/ModelById/ByScheduleId(id, userId)` — throws `ROUTINE_NOT_OWNED`
- `GoalService.checkIfGoalIsFromTheUserInContext` — throws `GOAL_NOT_OWNED`
- `QuickNoteService` does the same with `QuickNoteRepository.findByIdAndUserId` (and its locking twin for the task conversion): 404 `QUICK_NOTE_NOT_FOUND`
- Second Brain looks facts, questions, notes and weekly reviews up by id AND owner, so someone else's row reads as missing: 404 with the `SECOND_BRAIN_*_NOT_FOUND` key of its kind
- `CalendarService` looks every task up by id AND owner (`CalendarTaskRepository.findByIdAndUserId`), so someone else's task reads as missing: 404 `CALENDAR_TASK_NOT_FOUND`, never a NOT_OWNED key

The `User` entity cascades deletes to all owned entities.

## Configuration

Config is in `application.yaml` (not `.properties`). Environment variables are required — see `envExample` for the full list. Key ones: `TOKEN_SECRET`, `GOOGLE_CLIENT_ID/SECRET`, `COOKIE_SECURE`, `CORS_ALLOWED_PATTERN`, `FRONTEND_URL`, `MAIL_*`.

The `docs.import.*` properties configure which GitHub repository to pull documentation from.

Profile overlays:
- `application-test.yml` — Testcontainers Postgres 15 for integration tests (NOT H2; the datasource comes from `AbstractIntegrationTest`)
- `application-e2e.yml` — Postgres `beyou_e2e`, Flyway migrate + `validate` (was `create-drop` pre-cutover), auto-verify emails, rate limit off, calendar reminder mail off, Second Brain coach pass off
- `application-test.yml` also turns the calendar reminder mail off (`calendar.reminders.email-enabled: false`); the tests drive `CalendarReminderEmailService` directly
- `application-test.yml` turns the Second Brain coach pass off as well (`second-brain.coach.enabled: false`); the tests drive `SecondBrainCoachService.considerAccount` directly
- `application-prod.yml` — `ddl-auto: validate`, CORS wildcard rejected, Swagger off, actuator localhost-only

## Known Issues & Security (re-checked 2026-05-24)

See full report: `../relatories/backend-deployment-readiness-report.md`

### Audit 001 — 26/26 fixed
- ~~Hardcoded DB password~~ → `${DATABASE_PASSWORD}` (no fallback in prod)
- ~~`ddl-auto: update` in prod~~ → `validate` in prod profile
- ~~Actuator fully exposed~~ → `health,metrics,prometheus`, localhost-bound
- ~~`server.adress` typo~~ → Fixed
- ~~Grafana anonymous admin~~ → Auth required
- ~~No rate limiting~~ → Bucket4j, 17 tiers (auth, unsubscribe, agent, docs, photo, book-file, onboarding, second-brain, account-deletion, feedback, feedback-attachment, export, briefing, notebook-ai, notebook-source, write, read); first match wins, in that order (`RateLimitFilter`)
- ~~No security headers~~ → CSP, Referrer-Policy, Permissions-Policy
- ~~`isGoogleAccount` mass assignment~~ → Removed from `UserRegisterDTO`
- ~~Edit DTO validation bypass~~ → `@Min/@Max` + `@Valid` on controllers
- ~~CSP `connect-src 'self' *`~~ → Restricted to `'self' https://accounts.google.com https://www.googleapis.com`

### Audit 002 — backend items, re-checked 2026-05-24
- ~~`CategoryService.getCategory()` IDOR~~ ✅ Throws `CATEGORY_NOT_OWNED` (`CategoryService.java:50`)
- ~~`ScheduleService.update()` IDOR~~ ✅ Calls `getDiaryRoutineByScheduleId(scheduleId, userId)` which throws `ROUTINE_NOT_OWNED` (`ScheduleService.java:64`)
- ~~`CategoryEditRequestDTO` zero validation~~ ✅ `@NotBlank` + `@NotEmpty @Size(2..256)` + `@Size(max=1024)`
- ~~`CreateTaskRequestDTO` missing `@Min/@Max`~~ ✅ `@NotNull @Min(1) @Max(5)` on importance + difficulty
- ~~`GoalService.decreaseCurrentValue()` no floor guard~~ ✅ `Math.max(0, currentValue - 1)`
- ~~`ResetPasswordRequestDTO` `@Size(min=6)` vs 12-char policy~~ ✅ Now `@Size(min=12)`
- ~~`ServiceMethodsLogging` logs full args~~ ✅ Only logs `getArgs().length` (a count, no PII)
- ~~Docs search `limit` no `@Max`~~ ✅ `@Max(100)`

### Still open
- **`CreateGoalRequestDTO` accepts user-controlled `currentValue`** — a posted `status` of COMPLETED is now downgraded to IN_PROGRESS in the `Goal` constructor, so the "fake-completed" goal is gone. `currentValue` is still client-supplied; no XP path reads it, so the remaining impact is cosmetic.
- **BCrypt cost factor 10** — OWASP recommends 12. Low priority.
- **`DOCS_IMPORT_SECRET=something`** — replace with a 32+ char random secret.
- **No HTTPS/TLS in production docker-compose** — terminate at a reverse proxy in prod.

### Recently fixed (2026-05-23, during E2E test work)
- **`HabitGroupCheck.@UniqueConstraint`** referenced `check_date`, a column that lives on the parent `base_check` table due to `JOINED` inheritance. Schema DDL silently failed at startup → the `habit_group_check` table was never created → `GET /routine` 500'd (and Spring escalated to 403 with empty body) the moment any habit-group had checks to load. Constraint removed; uniqueness-per-day belongs at the service layer. Surfaced by `Beyou-e2e-tests/tests/routine-checkin.spec.ts`.
- **`DiaryRoutineMapper`** leaked lazy `habitGroupChecks` / `taskGroupChecks` collection proxies into the response DTO. Jackson serializes after the transaction commits, so it hit `LazyInitializationException`. Now wraps with `new ArrayList<>(...)` inside the mapper so the collection is materialized while the session is still open.

### CI / scanning
- GitHub Actions: `ci.yml` (build + tests), `codeql.yml` (Java SAST), `security-scan.yml` (OWASP Dependency-Check; needs `NVD_API_KEY` secret for non-rate-limited scans)

### Known design quirks (do not change without understanding)
- `XpCalculatorService` uses `Propagation.MANDATORY` — must always be called within an existing transaction
- Refresh token format is `{UUID}.{rawToken}`; stored as BCrypt hash; comparison is always hash-based
- `AuthenticatedUser` is a request-scoped Spring component, not a static helper
- `UserCacheEvictService` evicts ALL user caches on any write — intentionally broad for simplicity
- `CategoryRepository.findByUserId()` returns single Optional — likely dead code; `findAllByUserId` is the correct query
- `@CachePut`/`@CacheEvict` only work on public methods called through the Spring proxy (external calls); internal `this.method()` calls bypass the cache
- Tests bypass security filters (`addFilters = false` in MockMvc) and mock the service layer — they test HTTP binding, not business logic integration
- `application.yaml` hardcodes `ddl-auto: validate`; Flyway owns the schema and `SchemaOwnershipGuard` refuses boot if a mutating `ddl-auto` is set while Flyway is enabled
- `GoalController PUT /goal/complete` accepts a raw UUID as request body. Jackson deserializes from a JSON-encoded string (`"<uuid>"`), NOT a bare UUID. External clients (E2E `apiClient`) must `JSON.stringify(uuid)` or send the quoted form; the bare UUID returns 403. `PUT /goal/increase|decrease` moved to `UpdateGoalValueDTO` (`{goalId, value}`), where `value` is optional and defaults to 1.
- Goal `status` is derived and `complete` is the completion truth. `increaseCurrentValue` promotes `NOT_STARTED` → `IN_PROGRESS`; decrement leaves the status alone; `Goal(CreateGoalRequestDTO)` refuses to start a goal COMPLETED and `GoalMapper.updateEntity` carries completion forward, ignoring `dto.complete()`. Only `checkGoal` (PUT /goal/complete) flips completion, because that is the path that adds and removes XP. `V15__reconcile_goal_completion.sql` fixed the rows written before the invariant existed.
- `GET /user/export` reads the whole account in one transaction and is flat in query count, not linear —
  the four things that made it linear were: a transcript query per chat (`ChatService.exportForUser` now
  batches via `AgentMessageService.getMessagesByChat`), attachments+replies per submission
  (`FeedbackService.exportForUser` now batches both), and the routine's schedule, which cost two queries
  per routine because an EAGER `@OneToOne` is NOT joined into a derived query (now in
  `DiaryRoutineRepository`'s `@EntityGraph`) and `Schedule.days` was an unbatched `@ElementCollection`
  (now `@BatchSize(50)`). `UserExportQueryCountTest` guards the slope, not a ceiling — it seeds the same
  account at two sizes and fails if the count grows. It has its own rate-limit tier (`export:`, 5/hour)
  because the payload still grows with the account even though the query count does not.
- `RoutineSnapshotScheduler` runs per-timezone — bottleneck at scale with many distinct user timezones
- HikariCP pool at default 10 connections; configure explicitly for production load
- `e2e` profile boots via Flyway migrate + Hibernate `validate` (was `create-drop` pre-cutover) — `E2eSafetyCheck` still enforces that the JDBC URL contains `e2e` or `test`, so a misconfigured override can't point e2e at the dev `beyou` database. Local e2e data now persists across runs until manually reset
