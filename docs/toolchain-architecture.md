# Toolchain Architecture Guide

## Overview

Toolchain is the Java feature area for the CS Pathway learning experience. It supports three product concerns:

- Setup: collect and review evidence that a student's local development tools are ready.
- Scoring: record and display progress through the five learning levels.
- Station Helper: let a student ask an AI helper about the station they are on. Answers are not saved and do not reach a teacher. It replaced the red flag teacher help-request queue.

| Area | Location or prefix | Notes |
| --- | --- | --- |
| Java implementation | `src/main/java/com/open/spring/mvc/toolchain/` | Toolchain Java classes are consolidated in the `mvc.toolchain` package. |
| Teacher dashboard | `src/main/resources/templates/cs-pathway/read.html` | The existing dashboard template remains in the `cs-pathway` folder. |
| Public routes | `/api/cs-pathway/...` and `/mvc/cs-pathway/...` | URL prefixes do not have to match the Java package; these routes remain unchanged for client compatibility. |

## Toolchain agent

The Toolchain agent is a separate local program on the student's computer; this Spring repository provides its REST API, session storage, and server-side evaluation rules, not the agent implementation. The agent performs predefined checks for the station selected in the game and submits evidence. Spring evaluates that evidence; it never executes local commands.

### Interactive session flow

Follow the API exchange from session creation through server evaluation and game status:

1. **Start pairing - game to Spring.** The signed-in game calls `POST /api/toolchain/sessions` with a `stationId`. Spring associates the session with the student's UID and returns a session UUID and one-time pairing code.
2. **Pair the local agent.** The student enters the code into the local agent. The agent exchanges it once at `POST /api/toolchain/pair`; Spring consumes the code and returns a bearer token scoped to that session.
3. **Request a station check - game to Spring.** As the student reaches a station, the game calls `POST /api/toolchain/sessions/{sessionId}/check`. Spring updates the current station for the paired agent.
4. **Get the request and submit evidence - agent to Spring.** The agent polls `GET /api/toolchain/sessions/{sessionId}/next` with its bearer token, runs only its predefined checks for the requested station, then submits check identifiers, exit codes, and output to `POST /api/toolchain/sessions/{sessionId}/results`.
5. **Evaluate and report - Spring to game.** Spring validates the agent token and requested station, evaluates evidence with `ToolchainStationRules`, and stores the results. The signed-in game reads the current station status and checks from `GET /api/toolchain/sessions/{sessionId}` as a `StationView`.

One pairing covers the trail, so the game can request later station checks without pairing again. Before running any local command, the agent must require both explicit student confirmation and its own confirmation that the requested station maps to predefined checks. Pairing is not blanket approval. This approval gate belongs to the local agent and is not enforced by the Spring API. The agent must not accept executable commands from the server.

After a failed check the agent keeps watching that one station: it re-runs only the failed predefined checks and submits the station's evidence again when an answer changes, which is the `FAILED --> VERIFIED` transition below. The student's request for that station covers these re-runs. Watching ends when the station passes, the game asks about another station, or 30 minutes go by, and `--no-watch` turns it off. The agent does not read shell history or keystrokes.

Each failed `CheckResult` carries a `detail` (the general fix) and a `reason` (what was wrong in this student's evidence: command not found, timed out, the first line of the error, or the unexpected answer). Credentials inside URLs are removed by the agent and again by `ToolchainStationRules`.

After pairing, the agent opens the student's own shell with a status bar under it. Its wording, station names and settings live in `src/main/resources/data/toolchain-terminal.json`, served by `ToolchainTerminalService`; edit that file, not the agent. It is display text only and never holds commands for the agent to run. `{station}`, `{passed}`, `{total}`, `{label}`, `{reason}`, `{folder}` and `{shell}` are filled in by the agent, and a message without an `icon` shows the spinner. Roles are the `$terminal-*` colors in the pages repository's SASS.

Pairing codes and agent tokens are credentials: only their hashes are stored, and raw values must not be logged or shared. Their configured lifetimes are described below. The earlier macOS zsh shell helper is separate; it observes selected commands in an interactive shell but does not pair with the game or report station results.

### Pairing and station-check architecture

One-time web-to-machine pairing is a reusable pattern for evaluations where a web application coordinates with a local machine: authenticate the user, exchange a one-time code for a session-scoped credential, request bounded work, and evaluate submitted evidence on the server. The pattern can support other evaluation workflows; the controller, service, routes, session entity, and station rules shown here are the Toolchain-specific implementation. This repository does not currently provide a shared generic pairing component.

<!-- mermaid-checked: no \n, no em-dash/en-dash, no {} in labels, subgraphs are id["label"], arrows are -->|"label"|, all subgraphs closed by end, ids unique -->
```mermaid
flowchart TD
    subgraph UserSide["Toolchain user and local machine"]
        Student["Student"]
        Game["Signed-in game"]
        Agent["Local Toolchain agent"]
        Gate["User approval and agent check gate"]
    end
    subgraph ApiLayer["Toolchain REST API"]
        Api["ToolchainSessionApiRestController"]
        Pair["PairResponse DTO"]
        View["StationView DTO"]
    end
    subgraph ServerSide["Toolchain-specific server workflow"]
        Service["ToolchainSessionService"]
        Rules["ToolchainStationRules"]
        Repo["ToolchainSessionJpaRepository"]
        Session[("toolchain_session")]
    end

    Student -->|"uses"| Game
    Game -->|"starts session"| Api
    Api -->|"delegates"| Service
    Service -->|"creates session and code"| Repo
    Repo -->|"persists"| Session
    Game -->|"shows one-time code"| Student
    Student -->|"enters code"| Agent
    Agent -->|"exchanges code"| Api
    Api -->|"pairs agent"| Service
    Service -->|"consumes code and stores token hash"| Repo
    Service -->|"creates pairing response"| Pair
    Pair -->|"returned by controller as JSON"| Api
    Api -->|"returns scoped token"| Agent
    Game -->|"requests current station"| Api
    Api -->|"requests station check"| Service
    Service -->|"stores station request"| Repo
    Service -->|"returns current state"| View
    View -->|"returned by controller as JSON"| Api
    Api -->|"returns StationView"| Game
    Agent -->|"polls for requested station"| Api
    Api -->|"validates scoped token"| Service
    Api -->|"returns StationView"| Agent
    Agent -->|"requires both approvals before local commands"| Gate
    Gate -->|"runs predefined local checks"| Agent
    Agent -->|"submits evidence only"| Api
    Api -->|"validates session and station"| Service
    Service -->|"evaluates evidence"| Rules
    Rules -->|"returns CheckResult list"| Service
    Service -->|"stores evaluated results"| Repo
```

`StationView` is the response shape for requesting a station check, agent polling, result submission, and game status polling. It carries the session identifier, current `stationId`, lifecycle `status`, and evaluated `List<CheckResult>`; it is not the agent's raw evidence. The local agent's predefined commands are outside this Spring repository. `ToolchainStationRules` defines the server-side station/check allow-list and evaluates the agent's submitted evidence; it does not execute or authorize local commands.

The pairing code currently expires after **5 minutes**, and the scoped agent token after **4 hours**, as configured by `toolchain.pairing-code-lifetime` and `toolchain.agent-token-lifetime` in `application.properties`. These bounded credential lifetimes are configurable; keep machine credentials scoped to one session and require re-pairing after expiry. Expiration does not automatically delete the persisted session or its results. If the agent-token lifetime is tightened, update the property and this documentation together.

## Session lifecycle diagrams

These two diagrams follow `ToolchainSessionService` line by line. The first shows who calls whom for one pairing, and the second shows how a session's status changes. `EXPIRED` and `AGENT_EXPIRED` are never stored. `view()` reports them when a lifetime has passed.

```mermaid
sequenceDiagram
    participant Game as Signed-in game
    participant Api as ToolchainSessionApiRestController
    participant Svc as ToolchainSessionService
    participant Rules as ToolchainStationRules
    participant Db as toolchain_session table
    participant Agent as Local Toolchain agent

    Game->>Api: POST /api/toolchain/sessions with stationId
    Api->>Svc: start for the signed-in student
    Svc->>Rules: requireAccessible (unknown station is a 400)
    Svc->>Db: save row with status WAITING_FOR_AGENT and the code hash only
    Svc-->>Game: sessionId and one-time pairingCode
    Agent->>Api: POST /api/toolchain/pair with pairingCode
    Api->>Svc: pair
    Svc->>Db: consume the code atomically (single use, unexpired)
    Svc->>Db: save agent token hash and set status CHECKING
    Svc-->>Agent: agentToken scoped to this session
    Game->>Api: POST /api/toolchain/sessions/ID/check with stationId
    Api->>Svc: requestCheck (owner only, agent must be connected)
    Svc->>Db: set station and status CHECKING
    Agent->>Api: GET /api/toolchain/sessions/ID/next with bearer token
    Api->>Svc: nextRequest (token must match this session and be unexpired)
    Svc-->>Agent: StationView with the requested station
    Agent->>Api: POST /api/toolchain/sessions/ID/results with evidence
    Api->>Svc: submitResults
    Svc->>Rules: evaluate evidence (exit code 0 and output matches)
    Svc->>Db: save VERIFIED or FAILED with the check results
    Game->>Api: GET /api/toolchain/sessions/ID
    Api-->>Game: StationView with status and checks
```

```mermaid
stateDiagram-v2
    [*] --> WAITING_FOR_AGENT: game starts a session
    WAITING_FOR_AGENT --> CHECKING: agent pairs with the code
    WAITING_FOR_AGENT --> EXPIRED: code lifetime passes
    CHECKING --> VERIFIED: every check passes
    CHECKING --> FAILED: a check fails or is missing
    FAILED --> VERIFIED: agent reports again and every check passes
    FAILED --> CHECKING: game requests a check
    VERIFIED --> CHECKING: game requests a different station
    CHECKING --> AGENT_EXPIRED: agent token lifetime passes
    note right of AGENT_EXPIRED: Reported from any paired state once the token has expired
```

## Two setup/report mechanisms

There are two setup mechanisms in the code. They should not be confused just because both use pairing codes:

| Mechanism | Java package and API | Purpose and persisted state |
| --- | --- | --- |
| Setup report | `mvc.toolchain`; `/api/cs-pathway/setup-report/...` | A terminal submits a plain-text verifier report. `ToolchainReportEntity` stores the latest report keyed by student UID in `cs_pathway_setup_report`. An optional AI review summarizes the submitted evidence. |
| Interactive Toolchain Trail | `mvc.toolchain`; `/api/toolchain/...` | The game and a local agent exchange station-check requests and results. `ToolchainSessionEntity` stores a UUID session linked to a student UID and the current station in `toolchain_session`. Spring evaluates the submitted evidence against station rules. |

Neither client writes directly to the SQL table. The game and local agent call Spring REST endpoints; the services validate identity, pairing credentials, station, and evidence, and then Spring repositories persist the resulting state. The student UID associates a session with its owner, but the interactive agent protocol also uses a session UUID, current `stationId`, a one-time pairing code, and a scoped agent token. Score `levelKey` values are a separate concept from Toolchain `stationId` values.

The interactive Toolchain Trail flow is the request/response approach for live station checks. The setup-report flow is a separate report-submission and review implementation that remains in the code. Source code confirms both are implemented; it does not establish whether the report flow is still used by students. Confirm usage with the game owner before deprecating it. Do not silently conflate their records or routes.

## Application layers

The package follows the Spring MVC and persistence pattern used by the rest of this application:

- REST controllers expose JSON or plain-text HTTP operations. They translate HTTP input and authentication into service calls and translate results or errors into HTTP responses. The routes are use-case endpoints; they do not provide full CRUD for every resource.
- DTOs are Java records used to exchange request and response data. Keep API-specific request/response records inside their API controller, as in the agent API, and service-owned result records inside the service that produces them. Use short contextual names and a DTO comment explaining their purpose. Other callers and tests import the nested record from its owner. Jackson maps JSON properties to record components and back. Records are transport shapes, not database tables.
- JPA entities are Java objects mapped to database rows. `ToolchainReportEntity` and `ToolchainSessionEntity` are feature-owned entities. Scores reuse the shared `Stats` entity.
- Student identity comes from the active `Person` account model. "Student" in this guide and diagram describes the user's role, not a separate student table. `ToolchainScoresService.StudentRecord` is a dashboard DTO; the score service uses `PersonJpaRepository` to look up display names.
- `JpaRepository` interfaces provide persistence operations and derived queries. They are the Java persistence interface, not a separate SQL database or a hand-written SQL layer.
- Services contain business rules and coordinate repositories or external systems. `ToolchainReviewService` and `ToolchainChatService` use the [shared AI provider order](grading-architecture.md#provider-fallback); the other services manage pairing reports, scores, agent sessions, and station rules.
- `ToolchainMvcController` serves the Thymeleaf teacher/admin page at `/mvc/cs-pathway/read`. It supplies dashboard data to `templates/cs-pathway/read.html`; this is a server-rendered UI route, not a REST endpoint.
- `ToolchainSessionApiRestController`, `ToolchainSessionService`, `StationView`, `ToolchainStationRules`, and `ToolchainSessionEntity` implement the agent session lifecycle and station evidence evaluation.

## Current behavior

### REST operations

| Method | Route | Operation | Access |
| --- | --- | --- | --- |
| POST | `/api/cs-pathway/setup-report/pairing-code` | Issue or renew the signed-in student's terminal pairing code | Signed-in account |
| POST | `/api/cs-pathway/setup-report/{pairingCode}` | Submit plain-text verifier output | Public route; valid unexpired pairing code required |
| GET | `/api/cs-pathway/setup-report` | Read the signed-in student's latest report | Signed-in account |
| POST | `/api/cs-pathway/setup-report/review/{uid}` | Request an advisory AI review | Teacher or administrator |
| GET | `/api/cs-pathway/scores` | Read the signed-in student's level scores | Signed-in account |
| PUT | `/api/cs-pathway/scores/{levelKey}` | Record progress for one level | Signed-in account |
| POST | `/api/cs-pathway/chat` | Ask the Station Helper a question | Signed-in account |
| POST | `/api/toolchain/sessions` | Start an agent session and issue a pairing code | Signed-in account |
| POST | `/api/toolchain/pair` | Exchange a one-time code for a scoped agent token | Pairing code |
| GET | `/api/toolchain/terminal` | Text and settings of the agent's terminal, from `data/toolchain-terminal.json` | Public |
| POST | `/api/toolchain/sessions/{sessionId}/check` | Tell the paired agent which station to check | Session owner |
| GET | `/api/toolchain/sessions/{sessionId}/next` | Agent reads the current station request | Scoped agent token |
| POST | `/api/toolchain/sessions/{sessionId}/results` | Agent submits check evidence | Scoped agent token |
| GET | `/api/toolchain/sessions/{sessionId}` | Game reads the current session/check status | Session owner |

These routes provide reads and specific create/update actions. There is no delete endpoint, and not every resource offers all four CRUD operations.

The session UUID is not a student UID or a level key. The current pairing-code lifetime is 5 minutes and the agent-token lifetime is 4 hours; both are configurable in `application.properties`.

### Testing the REST API in VS Code

Use the VS Code REST Client extension with the two HTTP request files to exercise the API flows described above:

- [`api/cspathway.http`](../api/cspathway.http) tests the existing `/api/cs-pathway/...` compatibility routes for setup reports, scores, and the Station Helper chat. Those routes remain unchanged even though the Java types now live in `mvc.toolchain`.
- [`api/toolchain.http`](../api/toolchain.http) tests the interactive `/api/toolchain/...` agent/session API, including start, pair, poll, result submission, and session status.

Select the `local` or `deployed` REST Client environment before sending requests. Authenticate first for endpoints requiring the signed-in game/student. The agent HTTP file deliberately submits failing sample evidence by default; only replace it with actual local check output and exit codes when testing a successful station check.

The files reference variables such as `baseUrl`, `adminUid`, and `adminPassword`. Define their values under `rest-client.environmentVariables` in `.vscode/settings.json`, which is excluded from Git. Keep credentials and other secret values in local settings only; do not copy them into the `.http` files, documentation, or commits. Treat pairing codes and agent tokens returned in responses as credentials. Use only an environment and account you are authorized to test.

### Setup report flow

1. A signed-in student calls `POST /api/cs-pathway/setup-report/pairing-code`. The response is a `ToolchainReportService.PairingRecord` with `code` and `expiresAt` (Unix epoch milliseconds). Codes are eight characters, expire after 30 minutes, and an active code for the student is reused with its expiration extended.
2. The student's local verifier sends its plain-text output to `POST /api/cs-pathway/setup-report/{pairingCode}`. This upload route is permitted without a login because the terminal does not have the browser's JWT cookie; the short-lived pairing code identifies the student. The service checks the report length and required summary lines before saving it.
3. The student reads their latest report from `GET /api/cs-pathway/setup-report`. When no report exists, the response contains null report fields.
4. A teacher or administrator can request an advisory review with `POST /api/cs-pathway/setup-report/review/{uid}`. `ToolchainReviewService` uses the requester's keys, not the report owner's. It checks each provider's answer before accepting it, then combines the result with verifier warnings and failures. This is an assessment of submitted text, not independent proof that software is installed.

The persisted record is keyed by student UID in `cs_pathway_setup_report`. It stores the current pairing code and expiry, the latest verifier status and counts, the raw report, and its submission time. Timestamps are epoch milliseconds.

### Scoring flow

- A signed-in student reads progress with `GET /api/cs-pathway/scores`.
- The student records progress with `PUT /api/cs-pathway/scores/{levelKey}` and a JSON body such as `{"percentComplete": 60}`. The server derives the student UID from the authenticated principal rather than accepting it from the body.
- `ToolchainEnumLevels` defines the five stable level keys and their `submodule` numbers. Those numbers identify rows in the shared `Stats` table where `module` is `cs-pathway`; do not renumber them after data has been written.
- Progress is constrained to 0 through 100 and only moves forward. Missing levels are returned as zero percent. A level is finished at 100 percent.
- The teacher page combines score rows and setup reports.

### Station Helper flow

- The game's chat button sends `POST /api/cs-pathway/chat` with `levelKey`, `question`, `progress` (current station and its steps for the student's OS, verified stations, OS, a failed check) and the last few `history` turns. The page builds `progress` in the pages repo's `model/chatContext.js`.
- `ToolchainChatService` validates the level and question (at most 500 characters, one question per student every 3 seconds), clips every `progress` field to one short line, and puts the progress in the system instruction so the answer fits the student's station.
- Both Station Helper and GameBuilder's Build Helper use `ToolchainChatService.answer` and `AiPrompt.chat`. They try the signed-in user's Gemini and Groq, OCS Intelligence, then system Gemini and Groq. Missing providers are skipped. The same history and question go to each attempt.
- The rules tell the model to put each command in its own fenced code block and other exact text in single backticks; the game shows those as code with a Copy button.
- Nothing is stored: the conversation lives in the page. Errors are written for students and never name server settings.

## Persistence and security

- `cs_pathway_setup_report` and `toolchain_session` are initialized by `ToolchainReportTableInitializer` and `ToolchainSessionTableInitializer`. These `ApplicationRunner` components are needed because Hibernate uses `ddl-auto=none`. Keep their DDL and corresponding entity mappings aligned for both SQLite and MySQL.
- Score data is stored in the shared `Stats` table. Pathway queries are isolated in `ToolchainStatsJpaRepository`; do not create a second score table without a deliberate data migration.
- Interactive station sessions are stored in `toolchain_session`; this is separate from score rows and setup-report rows because it has its own pairing, token-expiry, station-request, and result lifecycle. `ToolchainStationRules` is the server-side allow-list and evaluator; a client must not determine its own pass/fail result.
- The server evaluates submitted check evidence but never runs commands on a student's machine. The external local agent must map station requests to predefined checks and require both explicit student approval and its own safety confirmation before executing any local command. Pairing alone must not authorize arbitrary command execution.
- The score and chat endpoints use the authenticated student principal. The pairing-code issue route and AI review route have explicit role rules. The text report upload is public at the HTTP layer and relies on a valid, unexpired pairing code in the service. The MVC dashboard is restricted to teachers and administrators. See `SecurityConfig` and `MvcSecurityConfig` for the actual access rules.
- Toolchain pair, poll, and result routes are public at the Spring Security matcher layer because the local agent has no browser JWT cookie; `ToolchainSessionService` requires a valid one-time pairing code or the session's scoped, unexpired bearer token. The game session routes require the signed-in owner.
- Treat pairing codes and agent tokens as credentials: keep them random, short-lived, validated on every use, and out of logs. Avoid logging raw verifier reports or command output, which may contain local machine details.

## Package organization and naming

The Java types are consolidated under `mvc.toolchain` so students can discuss scores, the Station Helper, setup reports, and interactive station checks in one place. The files use feature-first, role-suffix names such as `ToolchainReportEntity`, `ToolchainChatService`, and `ToolchainSessionTableInitializer`. API controllers, DTOs, and repositories retain their established role names. The Java type renames do not change API routes or database tables.

| Topic | Java types and responsibility |
| --- | --- |
| Reports | `ToolchainReport*` handles report pairing, uploads, and persistence. |
| Review | `ToolchainReviewService` produces the advisory AI assessment as its nested `EvidenceRecord`. |
| Station Helper | `ToolchainChat*` answers students' questions through `AiGradingRouter`; request records are nested in `ToolchainChatApiRestController`, and `ToolchainChatExceptionTooSoon` represents the question cooldown. |
| Sessions | `ToolchainSession*` manages the paired session, credentials, current station, and results. The local agent is a participant, not the server-side resource. |
| Station rules | `ToolchainStationRules` evaluates evidence and returns `CheckResult` records; it does not execute commands. |
| Scores | `ToolchainScores*` handles progress and dashboard summaries; `ToolchainStatsJpaRepository` accesses the shared `Stats` entity. |

The public routes retain both `/api/cs-pathway` and `/api/toolchain` prefixes. Those names are part of the existing game/agent contract and are deliberately not renamed along with Java packages and files. Renaming routes or database tables should be a separate, coordinated migration that updates external game/agent clients and persisted data as needed.

`ToolchainReport*` names the report system without restricting its Java types to setup reports. The current report validation and setup-review behavior are unchanged; supporting upgrade or other reports would require explicit changes to those rules. Existing `/setup-report` routes and the `cs_pathway_setup_report` table retain their compatibility names.

The red flag help-request queue (`ToolchainHelp*`, `POST /api/cs-pathway/help-requests`) was removed. Its `cs_pathway_help_request` table was left in place so saved requests are not lost; nothing reads or writes it now, and dropping it is a separate decision.

If the report-upload mechanism is no longer used, first confirm that its UI, REST clients, scripts, and saved reports are no longer needed. Then plan deprecation/removal separately instead of folding it into a package move.

The macOS zsh shell helper discussed alongside this feature is yet another separate piece: it watches selected commands in an interactive shell and can show local help, but it does not call `/api/toolchain`, pair with the game, or submit station results. It should not be confused with the local Toolchain Trail API agent.

## Change and documentation checklist

When extending CS Pathway or Toolchain Trail:

1. Keep responsibilities in their existing layer: HTTP handling in controllers, business rules in services, transport shapes in records, and table mappings in entities.
2. Keep API routes, DTO component names, HTTP status behavior, and security rules consistent. Update callers and tests when a JSON contract changes.
3. Keep the enum keys and score submodule numbers stable. Update both entity mappings and table initializer DDL when changing persisted columns.
4. Add or update focused JUnit/Mockito tests for the service behavior and controller contract where applicable.
5. Add plain-language JavaDoc to each new Java type and to public methods whose behavior or constraints are not obvious. Keep JavaDoc readable in the source editor; do not put HTML or Markdown diagrams in comments.
6. Update this guide when the architecture or observable behavior changes. The repository `README.md` and `AGENTS.md` link here so people and coding agents can find it.
