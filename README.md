# Beyou Backend

> REST API for **Beyou** — a personal productivity app for habits, goals, routines, tasks, and categories, with built-in XP/leveling gamification, a study notebook, and an AI assistant.

[![CI](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/ci.yml/badge.svg)](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/ci.yml)
[![CodeQL](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/codeql.yml/badge.svg)](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/codeql.yml)
[![Security Scan](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/security-scan.yml/badge.svg)](https://github.com/AndDev741/Beyou-backend-spring/actions/workflows/security-scan.yml)
[![Java 25](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/projects/jdk/25/)
[![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

Beyou helps people build better days: track habits, set goals, plan daily routines, and earn XP as they make progress. This repository is the **Spring Boot backend** that powers the web and mobile clients: the web app at [app.beyouweb.com](https://app.beyouweb.com) and the Android app on [Google Play](https://play.google.com/store/apps/details?id=com.beyou.mobile).

## Features

- **Domain model for productivity** — categories, habits, tasks, goals, and a polymorphic routine system with daily routines, sections, and item groups.
- **Gamification engine** — XP and leveling for the user, each category, and each habit, coordinated transactionally so a single check-in updates every affected entity in one response.
- **Daily routines & check-ins** — schedule routines, check/uncheck/skip items, track streaks ("constance"), and persist per-day snapshots. A single item can be limited to some of its routine's weekdays ("clean the fish tank only on Saturday"), and today's routine, the snapshot and the streaks all follow that.
- **Daily mood and journaling** — one entry per day on a five-point scale with an optional free-text note. Two write verbs on purpose: `PUT` replaces the day, `PATCH` sets only the level and cannot touch the note, so a client that never loaded somebody's diary cannot delete it.
- **Calendar and reminders**: one-off tasks on a date with an optional time and advance notice, shown next to each day's routine, goal deadlines and mood in one range read. The reminder instant is computed on the server in one function, the web app shows it as a browser notification, and a reminder nobody reacted to within an hour is mailed once. Completing one pays 10 XP to the user, and un-completing takes exactly that back. The assistant can read the calendar and add, move, complete and delete its tasks.
- **Ideas board**: quick notes on a free board, like post-its. Each note keeps the spot it was dropped on, and one created without a spot takes the first free cell of a grid the server owns, so the web board, the phone and the assistant put it in the same place. "Tidy up" lays the board out by colour. A note becomes a task once, in one transaction with its archiving. At most 200 notes on the board; archived ones do not count. No XP.
- **Second Brain**: one page that says whether a person is on course or drifting. `GET /second-brain` answers the whole page in one read: an overview with a verdict (on course, drifting, too early to tell), the goals closest to their end date, the last seven days of routines against the seven before, the categories ranked by what got done, the open questions, a short profile, and six switches for what the page may read. The overview is written by the model from the switched-on sources, the profile and recent answers; the clients rewrite it on the first visit of the account's own day. Questions are starter questions for an empty profile, one check-in a day, and follow-ups the model writes, never more than five open. An answer to a starter question becomes profile lines. The profile holds at most 20 lines of 200 characters and rides in the assistant's system prompt on every turn, as notes and never as instructions. The page also shows the memory: dated notes about the person's habits, goals, routines and categories, grouped by category on the server, at most 30 per thing. They come from answers (each new habit, goal or routine gets one question once the account has visited the page) and from the assistant's `rememberAboutUser` and `rememberAboutItem` tools; deleting a habit or goal hands its notes to its first category, and a routine's or a category's turn loose. The assistant's old hidden note (`users.user_context`) is shown sentence by sentence to keep in the profile or discard, and nothing writes it any more. Nothing on the page reaches the model until the person has asked for a first overview, and the diary text is never a source. Once a week has closed with something in it, the page shows that week's review: the routine against the week before and day by day, the items that slipped and the ones that held, the goals completed, moved and behind, the life areas, the mood level when that source is on, and a paragraph the model writes for an account that started the AI side. The person can leave one line about what they want from the coming week, and the assistant reads it. The same read carries the routine percent of the last eight closed weeks, up to six patterns found over those weeks by fixed rules (a habit missed on one weekday, one fading or coming back, one skipped most of the time, one kept for weeks on end, an area falling or rising, the routine moving with the mood level) and up to three things the person is drifting from now: days with nothing checked, a habit they used to keep, a goal behind its pace. A slipping habit or a goal behind gets one question, with at most two of them open and none repeated about the same thing for 21 days. A daily pass at eight in the morning of each account's timezone writes the review and asks those questions for the accounts that use the page. For an account that turned Second Brain mail on (it starts off) the pass also mails a review nobody opened in the three days after its week, or a drift question left unanswered for two days, and never more than one mail a day. `DELETE /second-brain/insight` turns the AI side off again.
- **Outside apps for the assistant**: a person connects their Google account under Connected apps (in the assistant, and on the Second Brain page) and gives the assistant Google Calendar and Gmail, each at its own level: off, read only, or read and act. It then reads the day's events next to the Beyou routine and searches and reads mail (`getGoogleCalendar`, `searchGmail`, `readGmailMessage`). Whatever it wants to do outside Beyou is a proposal: a new calendar event or an email goes into an approval queue (`queueGoogleCalendarEvent`, `queueEmail`) and the conversation carries on. The person answers each card with Approve or Reject, and approving is the only thing that writes to Google. The refresh token is stored encrypted, mail and events are never stored, and what other people wrote reaches the model fenced as data. After a turn has read mail or the calendar, the tools that edit, delete or remember are held back until the person's next message (`OutsideContentGuard`). An opt-in daily check reads new mail and the next three days and writes a note in its own conversation only when something deserves it, with its proposals in the same queue.
- **beFree for an administrator's account**: beFree is a separate finance ledger that speaks MCP behind its own sign-in. With `BEFREE_URL` set, an account with the `ADMIN` role finds it under Connected apps, signs in at beFree and allows reading, or reading and changing. The assistant then has three tools in front of whatever beFree publishes: `listBefreeTools` asks what exists, `callBefreeRead` calls a tool beFree marks as read-only, and `queueBefreeAction` proposes a call to one that changes the ledger. A proposed change is a card in the same approval queue, and Approve is the only thing that writes to the ledger. Every other account is told nothing about it: no block on the page, no tool, no line in the prompt. The refresh token is stored encrypted and replaced on every renewal, no ledger entry is stored in Beyou, and a turn that read the ledger is held back like one that read mail.
- **Notion for an administrator's account**: the same shape over the MCP server Notion hosts (`https://mcp.notion.com`). The account signs in at Notion and picks a workspace, and the assistant gets `listNotionTools` (an overview first, then one tool's full instructions on a second call), `callNotionRead` and `queueNotionAction`. Notion's consent screen has no reading-only choice, so the level set in Beyou is the only limit: at `READ` the assistant is handed the reading tools alone, and at `ACT` a change still waits as a card for Approve. A done card links to the page when Notion's answer named one. This server registers itself at Notion as a public client with PKCE, checks the issuer Notion names on the way back, stores the refresh token encrypted and keeps the workspace's name. No page is stored in Beyou. Notion's own REST API and an integration secret are not used.
- **MCP server for outside agents**: Claude, ChatGPT or a coding agent can work with a person's Beyou at `/api/v1/mcp`, with the assistant's own tools (`domain/aiAgent` beans, minus the two that only mean something in its chat, plus `getBeyouContext`). The person pastes the address into the agent, signs in on the web app's consent page and picks two things: read only or read and change, and whether the agent reaches the apps connected to Beyou. The sign-in is OAuth 2.1 with PKCE and self-registration, only for the callbacks on an allowlist and for loopback addresses. Tokens are stored as hashes, open `/mcp` alone, and stop working on the request after Disconnect. Anything an agent wants to send or change outside Beyou still waits in the approval queue, and a connection that has read mail or another app may not edit or delete for five minutes. Both generations of the protocol are spoken: revision 2026-07-28 and the three before it.
- **Phone notifications for the assistant**: a phone that asked for them is told when the assistant's own check wrote a note, and when proposals have waited a quarter of an hour for an answer. They go through Firebase Cloud Messaging (`FCM_SERVICE_ACCOUNT_JSON`), in fixed words that never carry what the assistant read. Without the key nothing is sent and the phone is told there is no push here.
- **Study notebook** — topics laid out as roadmap boards whose nodes are pages of notes, flashcards scheduled by SM-2 (reviewed all at once or one topic at a time), and sources (PDF, web link, pasted text) read in the background into passages that the study AI answers from with citations. The study room's chat also answers past them from the model's own knowledge and says where it does. A PDF uploaded from the app is kept on the uploads volume for the book reader (60 MB per file, 1 GB per account), read from disk on a queue of its own, and served to the reader through a signed, expiring link that answers byte ranges; the reader adds highlights, a saved reading position, search in the book, questions about a selected passage and quotes in the notes. PDFs added before files were kept can have their file attached, which completes their reading without touching the passages already stored. A PDF behind a link is still parsed in memory and not kept; link sources refuse private-network addresses (SSRF). The AI also draws diagrams (flow, map, cycle, sequence, layers, timeline) on a page, in the study room's chat and from the assistant: the model fills a small spec, the server cleans it, and the clients lay it out in the theme's colors. No model-written SVG or HTML reaches the screen.
- **Study cycles** — the *ciclo de estudos* method on top of the notebook: an ordered queue of blocks over subjects (a notebook topic or any page inside one, never one inside another), planned from each subject's importance and mastery and the week's minutes, that moves forward lap by lap. A block asks for minutes (TIME) or for a concept understood (GOAL: the subject's next roadmap page, or a chosen one, optionally with its quiz passed). Finished pomodoros on pages inside a subject and sessions logged by hand credit the queue, a page marked done closes its block, and today's slice of every cycle (with clock times when the day has a start) feeds the notebook home, the dashboard, the Daily Briefing and the assistant. No XP.
- **AI assistant** — a streaming chat (Spring AI, against any OpenAI-compatible endpoint) whose tools call the same domain services as the REST API, so every action it takes passes the same ownership checks and validation as a button click. Plus stateless onboarding suggestions.
- **Authentication** — email/password and Google OAuth, JWT access tokens, refresh-token rotation, email verification, and password reset.
- **Production hardening** — per-endpoint rate limiting (Bucket4j), Caffeine caching, security headers/CSP, ownership checks (IDOR-safe), and structured i18n-friendly error keys.
- **Observability** — Actuator + Prometheus metrics on a separate, localhost-bound management port.
- **Live docs import** — pulls architecture/API/blog/project markdown from a GitHub repo and serves it through the API.

## Tech stack

| Area | Choice |
|------|--------|
| Language / runtime | Java 25 |
| Framework | Spring Boot 4 (Spring MVC, virtual threads enabled) |
| Persistence | Spring Data JPA / Hibernate, PostgreSQL |
| Security | Spring Security, JWT (`java-jwt`), Google OAuth |
| AI | Spring AI (`ChatClient`, OpenAI starter — provider-agnostic) |
| Notebook sources | Apache PDFBox (PDF text), jsoup (HTML to text) |
| Caching | Spring Cache + Caffeine |
| Rate limiting | Bucket4j |
| API docs | springdoc OpenAPI (the spec only, no Swagger UI) |
| Mail | Spring Mail (password reset, verification) |
| Testing | JUnit 5, Mockito, Spring Security Test, **Testcontainers** (PostgreSQL) |
| Build | Maven, Lombok, OWASP Dependency-Check |

## Getting started

### Prerequisites

- **JDK 25**
- **Maven 3.9+** (a `mvnw.cmd` wrapper is provided for Windows; on Linux/macOS use a system `mvn`)
- **PostgreSQL** (locally expected on port `5490`, database `beyou`) — or use the Docker setup below
- **Docker** — required to run the test suite (Testcontainers boots a throwaway PostgreSQL)

### Configuration

Configuration lives in `application.yaml` and is driven entirely by environment variables. Copy `envExample` to a `.env` (or export the variables) and fill in the blanks.

> [!IMPORTANT]
> `TOKEN_SECRET`, `DATABASE_PASSWORD`, and the Google/mail credentials have no safe defaults. Set them before starting the app. Never commit real secrets — use environment variables or a secret manager.

| Variable | Purpose | Default |
|----------|---------|---------|
| `SPRING_PROFILES_ACTIVE` | Active profile (`dev`, `prod`, `test`, `e2e`) | `dev` |
| `DATABASE_URL` | JDBC URL | `jdbc:postgresql://localhost:5490/beyou` |
| `DATABASE_USERNAME` / `DATABASE_PASSWORD` | DB credentials | `postgres` / — |
| `TOKEN_SECRET` | JWT signing secret | — |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | Google OAuth | — |
| `OIDC_OMELHORSITE_ISSUER` / `OIDC_OMELHORSITE_CLIENT_ID` / `OIDC_OMELHORSITE_DISPLAY_NAME` / `OIDC_OMELHORSITE_TRUST_EMAIL_VERIFIED` | A federated sign-in provider; blank issuer or client id means the provider is off | — / — / `O Melhor Site` / `false` |
| `FRONTEND_URL` | Allowed redirect / link base | `http://localhost:3000/` |
| `COOKIE_SECURE` / `COOKIE_SAME_SITE` | Refresh-cookie flags | `false` / `Lax` |
| `CORS_ALLOWED_PATTERN` | Allowed CORS origin pattern (wildcard rejected in `prod`) | `*` |
| `MAIL_*` | SMTP host/port/credentials for transactional email | — |
| `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` | The one OpenAI-compatible endpoint behind the assistant, onboarding, the study notebook and the briefing prose. Provider choice and fallback belong to the gateway at that URL. With any of the three unset the app boots and the AI features answer as unavailable | — |
| `NOTEBOOK_EMBEDDING_BASE_URL` / `NOTEBOOK_EMBEDDING_API_KEY` / `NOTEBOOK_EMBEDDING_MODEL` | The study notebook's one embedding model; no key means full-text search only. `MISTRAL_API_KEY` is read here and nowhere else | Mistral's endpoint / `MISTRAL_API_KEY` / `mistral-embed` |
| `CALENDAR_REMINDER_EMAILS_ENABLED` / `CALENDAR_REMINDER_DAILY_CAP` / `REMINDER_HEARTBEAT_URL` | Calendar reminder mail: on by default (an incident switch, off in `test` and `e2e`), its own daily budget, and the reminder pass's heartbeat (blank means none) | `true` / `150` / — |
| `SECOND_BRAIN_COACH_ENABLED` / `SECOND_BRAIN_COACH_LOCAL_HOUR` / `SECOND_BRAIN_COACH_HEARTBEAT_URL` | Second Brain's daily pass (weekly review, drift questions, the two opt-in mails): on by default (an incident switch, off in `test` and `e2e`), the hour it runs at in each account's own timezone, and its heartbeat (blank means none) | `true` / `8` / blank |
| `CONNECTIONS_GOOGLE_ENABLED` / `CONNECTIONS_TOKEN_KEY` | Google Calendar and Gmail for the assistant, through the same OAuth client and return address as Google sign-in. The Calendar API and the Gmail API must be enabled in that Google Cloud project. The key (32 bytes, base64) encrypts the stored refresh tokens; blank derives it from `TOKEN_SECRET` | `true` / blank |
| `BEFREE_URL` / `CONNECTIONS_BEFREE_ADMINS_ONLY` | beFree as a connected app for `ADMIN` accounts. Blank leaves the feature out. Set it to beFree's address and add this server's `FRONTEND_URL`, exactly as written, to `BEFREE_OAUTH_ALLOWED_REDIRECT_URIS` on beFree's side. The second switch stays on anywhere real; the `e2e` profile turns it off because nothing may grant the admin role there | blank / `true` |
| `NOTION_MCP_URL` / `CONNECTIONS_NOTION_ADMINS_ONLY` | Notion as a connected app for `ADMIN` accounts, through Notion's hosted MCP server. The address has a working default, so nothing has to be set; a blank value leaves the feature out. Notion accepts any redirect a client registers, so nothing is configured on Notion's side. Opening it to every account is the second switch | `https://mcp.notion.com` / `true` |
| `FCM_SERVICE_ACCOUNT_JSON` / `PUSH_REMINDER_ENABLED` | Phone notifications for the assistant. The first is the service account document from the Firebase console, as JSON on one line or as Base64; empty leaves push off. The second is a kill switch for the reminder of waiting proposals (`PUSH_REMINDER_AFTER_MINUTES`, `PUSH_REMINDER_COOL_DOWN_MINUTES` tune it) | empty / `true` |
| `MCP_PUBLIC_URL` / `MCP_OAUTH_ALLOWED_REDIRECT_URIS` | The MCP server for outside agents. Neither has to be set. The first is the origin written into the OAuth documents when the request's `Host` is not it. The second replaces the list of addresses a sign-in may return to; loopback addresses are always accepted | read off the request / the callbacks of Claude, ChatGPT, VS Code and Cursor |
| `AGENT_PASS_ENABLED` / `AGENT_PASS_LOCAL_HOUR` | The assistant's own daily check of new mail and the calendar, for accounts that switched it on: an incident switch for the scheduled run (off in `test` and `e2e`) and the hour it runs at in each account's timezone | `true` / `7` |
| `BRIEFING_NARRATION_ENABLED` / `BRIEFING_RETENTION_DAYS` | Daily Briefing: the LLM prose under the facts, and how many days of briefing rows to keep | `true` / `30` |
| `TAVILY_API_KEY` / `NOTEBOOK_DISCOVERY_GEMINI_API_KEY` / `NOTEBOOK_DISCOVERY_GEMINI_MODEL` | "Find sources for me": Tavily when its key is set, otherwise Gemini with Google Search when its own key is (needs billing); neither turns the feature off | — / — / `gemini-flash-latest` |
| `DOCS_IMPORT_*` | GitHub repo + secret for docs import | see `envExample` |
| `MANAGEMENT_PORT` / `ACTUATOR_ENDPOINTS` | Actuator server | `9091` / `health,metrics,prometheus` |

See [`envExample`](envExample) for the full list.

### Run

```bash
# Linux / macOS (system Maven)
mvn spring-boot:run        # starts on http://localhost:8099

# Windows
mvnw.cmd spring-boot:run
```

Build a runnable JAR:

```bash
mvn package -DskipTests
java -jar target/backend-0.0.1-SNAPSHOT.jar
```

### Run with Docker

The multi-stage [`Dockerfile`](Dockerfile) provides `dev` (hot reload via `spring-boot:run`) and `runtime` (slim JRE, non-root) targets, both exposing `8099` (app) and `9091` (management).

```bash
docker build --target runtime -t beyou-backend .
docker run -p 8099:8099 -p 9091:9091 --env-file .env beyou-backend
```

The `runtime` build also starts the app once against a throwaway Postgres and stores its loaded classes in an [AOT cache](docker/aot/cache.options), which saves about 100 MB of memory and halves the start-up time. That step adds a minute or two and needs about 3 GB of memory. The traffic it learns from is in [`docker/aot/train.py`](docker/aot/train.py).

> [!TIP]
> For a full local stack (PostgreSQL + backend + frontend with hot reload), use the orchestration scripts in the sibling `Beyou-dev-env` repository (`./scripts/up-dev.sh`).

## API

All endpoints are served under the `/api/v1` context path, e.g.:

```
POST http://localhost:8099/api/v1/auth/login
```

The Actuator/management server runs separately on port `9091` and is **not** versioned — `/actuator/health` stays at the root. The generated OpenAPI spec is served in non-production profiles at `/api/v1/v3/api-docs`.

The same spec is committed as [`openapi.json`](openapi.json). The frontend's CI compares its contract types with it, and `ApiDocsEndpointTest` fails when it is stale. After changing a route or a DTO, write it again:

```bash
./mvnw test -Dtest=ApiDocsEndpointTest -Dopenapi.write=true
```

[`mcp-tools.json`](mcp-tools.json) lists the tools `/mcp` offers, written the same way by `McpServerIT`:

```bash
./mvnw test -Dtest=McpServerIT -Dopenapi.write=true
```

Two DTOs with nested records of the same name (`Day`, `Item`) end up as one schema. Give the second one its own name with `@Schema(name = "...")`.

### Endpoint groups

| Base path | Responsibility |
|-----------|----------------|
| `/auth` | Register, login, refresh, logout, Google OAuth, federated OIDC sign-in and linking, email verification, forgot/reset password |
| `/user` | Profile; `/user/export` for data export |
| `/category` | Categories with XP/leveling |
| `/habit` | Habits linked to categories |
| `/task` | Tasks linked to categories |
| `/goal` | Goals (increase / decrease / complete — only `complete` awards XP; archive / restore, sub-goals included, moves no XP) |
| `/routine`, `/schedule` | Daily and list routines, scheduling, and per-day snapshots (`/routine/snapshot`) |
| `/daily-briefing` | The new-day dialog: yesterday's unresolved items, what is coming today and the goals ahead with their pace, plus a `secondBrain` section (an unopened weekly review, what the person is drifting from) for an account that uses that page. `GET /narrative` is the poll for prose that lands after the first request stops waiting; `POST /seen` acknowledges it |
| `/mood` | One entry per day: `PUT` replaces it, `PATCH` sets the level only, `GET` reads a date range |
| `/focus` | Focus Mode history: completed timer cycles and per-item micro-tasks |
| `/calendar` | A range of days with their tasks, routines, goal deadlines and mood (`GET /calendar`, at most 62 days), and dated tasks under `/calendar/tasks`: create, edit, delete, complete (pays XP), acknowledge a reminder, and the upcoming reminders. Someone else's task answers 404 `CALENDAR_TASK_NOT_FOUND` |
| `/quick-notes` | The Ideas board: the notes on it (`GET /quick-notes`) and the archive (`GET /quick-notes/archived`, newest 100), create (placed on the first free grid cell when no spot is sent), edit, save positions (`PUT /quick-notes/layout`, all or none), tidy, archive, restore, delete, and turn a note into a task (`POST /quick-notes/{id}/task`). Someone else's note answers 404 `QUICK_NOTE_NOT_FOUND`; a full board (200) and a second conversion answer 409 |
| `/second-brain` | The Second Brain page in one read (`GET /second-brain`), the source switches (`PUT /second-brain/sources/{source}`), the profile lines (create, edit, delete under `/second-brain/facts`; a full profile answers 409 `SECOND_BRAIN_FACT_LIMIT_REACHED`), the questions (`POST /second-brain/questions/refill`, then `/questions/{id}/answer` and `/questions/{id}/skip`; a closed question answers 409 `SECOND_BRAIN_QUESTION_CLOSED`) the overview (`POST /second-brain/insight/refresh`, `AI_UNAVAILABLE` with no model; `DELETE /second-brain/insight` deletes it and turns the AI side off), the weekly reviews (`POST /second-brain/reviews/write` writes the last closed week's and answers 204 when the week has nothing to say, `GET /second-brain/reviews?limit=` lists them newest first, `POST /second-brain/reviews/{id}/seen`, and `PUT /second-brain/reviews/{id}/intention`, which answers 409 `SECOND_BRAIN_REVIEW_CLOSED` once a newer review exists), the memory notes (`PUT`/`DELETE /second-brain/notes/{id}`) and the old hidden note (`POST /second-brain/old-note/keep`, `POST /second-brain/old-note/discard`, `DELETE /second-brain/old-note`; a sentence the note lacks answers 404 `SECOND_BRAIN_OLD_NOTE_LINE_NOT_FOUND`). Someone else's line, question, note or review answers 404 |
| `/notebook` | Study notebook: topics and pages (a topic can be archived, `PUT /notebook/topics/{id}/archive`), roadmap boards, flashcards and reviews (one topic's queue with `?topicId=`), sources, the book reader (`/notebook/sources/{id}/file|complete|file-url|reading|search|highlights`, `/notebook/highlights/{id}`, and the signed `GET /notebook/book-files/{id}`, the one notebook route with no session), the study room, roadmap drafts kept until a topic is made from them (`/notebook/drafts`), the notebook AI (`/notebook/ai/**`, its own rate-limit tier, diagram generation included), and study cycles (`/notebook/cycles`: list, plan preview, create, today's slice, edit, block order, archive, history) with manual study sessions (`/notebook/sessions`) |
| `/check-history` | The day-by-day record behind every streak strip, for any checkable owner |
| `/xp` | XP history per owner, for the dashboard charts |
| `/feedback` | Feedback submissions and replies (`/feedback/admin` requires ADMIN) |
| `/ai/agent` | The assistant: chats, messages, and the SSE stream |
| `/connections` | Outside apps the assistant may read. `GET /connections` is the page's state; `POST /connections/google/start` answers Google's consent address for the levels asked; `POST /connections/google/complete` takes the `code` and `state` Google returned (a state another account started, a spent one or one older than 15 minutes answers 400 `CONNECTION_TICKET_INVALID`); `PUT /connections/google/sources/{GOOGLE_CALENDAR\|GMAIL}` sets a level (409 `CONNECTION_CONSENT_NEEDED` above what Google granted); `DELETE /connections/google` revokes and forgets. For an administrator the answer also carries `befree`, with its own routes: `POST /connections/befree/start` (a level, `READ` or `ACT`) answers beFree's consent address, `POST /connections/befree/complete` takes the `code` and `state`, `PUT /connections/befree/level` sets the level, `DELETE /connections/befree` revokes and forgets. To any other account these four answer 400 `CONNECTION_UNAVAILABLE`. `notion` rides in the same answer with the same four routes under `/connections/notion` (`complete` also takes `iss`, the issuer Notion named on the way back, and a code that names another issuer answers 400 `CONNECTION_OAUTH_FAILED`); a connected Notion takes any level without a second trip |
| `/agent/approvals` | What the assistant proposed outside Beyou: `GET` lists `pending` and `recent`, `POST /{id}/approve` runs one (the only route that writes to Google, to beFree or to Notion; it answers the card still `PENDING` with an `errorKey` when it cannot run yet), `POST /{id}/reject` closes it. An answered card answers 409 `APPROVAL_CLOSED`, a late one 409 `APPROVAL_EXPIRED`, someone else's 404 `APPROVAL_NOT_FOUND` |
| `/agent/home`, `/agent/proactive` | The assistant's first read (`GET /agent/home`: cards waiting, the own check's switch and last note), the switch (`PUT /agent/proactive`), one check now (`POST /agent/proactive/run`, on the agent's quota) and `POST /agent/home/seen` |
| `/mcp` | The MCP endpoint outside agents talk to (`POST` only, one JSON-RPC message, no session). Takes an agent's token and refuses a session's JWT |
| `/oauth` | An agent's sign-in: `POST /register`, `/token` and `/revoke`, open to every origin. The discovery documents are at the root of the host, `/.well-known/oauth-protected-resource` and `/.well-known/oauth-authorization-server` |
| `/connections/agents` | The person's side: `GET` answers the address to give an agent and the agents let in, `DELETE /{id}` disconnects one, `GET` and `POST /authorize` are the consent page |
| `/onboarding` | Stateless AI onboarding suggestions |
| `/notification` | Engagement-mail, calendar reminder and Second Brain mail preferences (`/notification/preferences`, a partial `PUT`; `secondBrainEmail` is the one switch that starts off) and the unauthenticated unsubscribe link, which turns the nudges and Second Brain mail off together |
| `/notification/push` | Phone notifications for the assistant: `GET` says whether this server can send, `PUT /device` stores the phone's Firebase token (`{token, platform}`, sent again on every start), `POST /device/forget` removes it. Five phones per account |
| `/user/photo` | Profile photo upload, fetch and removal |
| `/docs/**` | Architecture, API, blog, project docs, and search (admin import behind a secret header) |

### Authentication flow

- **Access token** — short-lived JWT (15 min), returned in the `X-Access-Token` response header and sent on each request.
- **Refresh token** — long-lived (15 days). Web clients receive it as an `httpOnly` cookie; mobile clients use the `X-Client` / `X-Refresh-Token` header transport.
- `SecurityFilter` validates the JWT on every request except the public auth and docs endpoints. `/mcp` is the exception with a check of its own: `McpAccessFilter` takes an outside agent's token there and nowhere else. Domain services verify entity ownership before any read or mutation.

## Testing

```bash
mvn test                                   # all tests (needs Docker for Testcontainers)
mvn test -Dtest=ClassName                  # single test class
mvn test -Dtest=ClassName#methodName       # single test method
```

Unit/controller tests run under the `test` profile against a Testcontainers PostgreSQL instance. Controller tests use `@SpringBootTest` + MockMvc with the service layer mocked, exercising HTTP binding rather than full integration.

End-to-end tests (Playwright) live in the sibling `Beyou-e2e-tests` repository and drive the full stack against a dedicated `beyou_e2e` database.

> [!CAUTION]
> The `e2e` profile runs against a dedicated `beyou_e2e` database. `E2eSafetyCheck` refuses to start unless the JDBC URL contains `e2e` or `test`, so a misconfigured override can't wipe development data.

## Project structure

```
src/main/java/beyou/beyouapp/backend/
├── controllers/        REST controllers (domain + docs/)
├── domain/             category, habit, task, goal, routine, mood, focus, calendar,
│                       quicknote, secondbrain, notebook, checkday, xpday, briefing,
│                       feedback, aiAgent, connections, common
├── mcp/                The MCP server for outside agents: protocol, tool catalog, oauth/
├── security/           JWT, refresh tokens, password reset, rate limiting
├── user/               User entity (UserDetails), service, Google OAuth
├── docs/               GitHub-backed docs import (architecture, api, blog, project, search)
├── exceptions/         GlobalExceptionHandler + BusinessException / ErrorKey
├── notification/       EmailService, engagement nudges, mail, reminder and Second Brain mail preferences
├── AOP/                Controller & service logging aspects
├── monitoring/         User-id MDC filter, activity tracking, scheduled-job heartbeats
└── config/             Cross-cutting configuration
```

### Profiles

| Profile | Database | `ddl-auto` | Notes |
|---------|----------|-----------|-------|
| `dev` | PostgreSQL `beyou` | `validate` | Local development |
| `prod` | PostgreSQL | `validate` | CORS wildcard rejected, `/v3/api-docs` off, actuator localhost-only |
| `test` | Testcontainers PostgreSQL | `validate` | Unit/integration tests |
| `e2e` | PostgreSQL `beyou_e2e` | `validate` | Playwright suite; auto-verifies e-mails, rate limiting off, Google, beFree and Notion replaced by in-memory stand-ins |

Flyway owns the schema in every profile: migrations under `db/migration/` create and evolve every
table, `ddl-auto` is `validate` everywhere, and `SchemaOwnershipGuard` refuses to boot if a
mutating `ddl-auto` is set while Flyway is enabled. An entity field with no matching column fails
startup rather than silently rewriting the database.

## Related repositories

Beyou is split across several repositories:

- **Beyou-backend-spring** — this repo (Spring Boot API)
- **Beyou-Frontend** — React + Vite web client
- **Beyou-e2e-tests** — Playwright end-to-end suite
- **Beyou-dev-env** — Docker Compose orchestration for local development
- **Beyou-arch-design** — OpenAPI specs and architecture/design docs (bilingual)

## License

Apache License 2.0 — see [LICENSE](LICENSE).
