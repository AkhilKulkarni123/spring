# Grading Architecture Guide

## Overview

Assignment grading covers a submission from the moment it is saved to the last teacher review after the assignment closes:

- **Before close.** Each submission is graded by the AI. Teachers and student teachers (assignment creators and assigned graders) can replace that grade with a manual one, remove it again, or ask for an AI re-grade.
- **Close.** A teacher closes the assignment once. Every grade becomes final and is copied to the gradebook (`SynergyGrade`). There is no reopen.
- **Reviews and petitions.** After close, a grade changes only through a review: a teacher opens one, records evidence and decides. A student can petition their own grade, which a teacher decides the same way.

The code lives in `src/main/java/com/open/spring/mvc/assignments/`. The Spring tracker (`/mvc/assignments/tracker`, `static/js/grading/`) is the teacher UI; students see grades and file petitions on the Pages submissions page (`assets/js/submissions/grading.js`).

## The standard files

Grading follows the `mvc/toolchain` and `mvc/calendar` layout. `AssignmentSubmission`, its `AssignmentSubmissionJPA` repository and `AssignmentSubmissionAPIController` are older and keep their names until the assignments package moves.

| File | Job |
| --- | --- |
| `GradeReviewApiRestController` | `/api/grade-reviews`: reviews and petitions. Holds the request records and the `ReviewView` and `PetitionView` responses. |
| `AssignmentClosureApiRestController` | `POST /api/assignments/{id}/close`. |
| `GradeReviewEntity`, `SubmissionGradeEventEntity` | One row of `assignment_grade_review` and `assignment_submission_grade_event`. |
| `GradeReviewJpaRepository`, `SubmissionGradeEventJpaRepository` | Read and write those tables. |
| `SubmissionGradingService` | The grading rules. Every write to a submission's content or grade goes through it. |
| `AssignmentClosureService`, `FinalGradeTransfer` | Close an assignment, then copy its grades to the gradebook. |
| `GradeReviewService` | Open, petition, collect evidence, decide. |
| `SubmissionAiGrader` | Calls the AI outside any transaction and records the result for the revision it graded. |
| `AssignmentTableInitializer`, `AssignmentSubmissionTableInitializer`, `SubmissionGradeEventTableInitializer`, `GradeReviewTableInitializer` | Create or upgrade each table at startup, because `ddl-auto` is `none`. They share `TableSchema` for the SQLite and MySQL differences. |

Services return a typed `GradingOutcome`. `GradingResponse.statusOf` is the only place an outcome becomes an HTTP status, and the pages hold the text for each one. `GradingOutcomeTextTest` (Spring) and `tests/test_submission_grading.mjs` (Pages) fail if an outcome has no text.

## Lifecycle

Blue is the AI, green is a person, purple is the close, red is a refusal, and amber is the effective grade.

<!-- mermaid-checked: no \n, no em-dash/en-dash, no {} in labels, subgraphs are id["label"], arrows are -->|"label"|, all subgraphs closed by end, ids unique -->
```mermaid
flowchart TD
    classDef ai      fill:#dbeafe,stroke:#2563eb,stroke-width:1.5px,color:#0c2d6b
    classDef manual  fill:#dcfce7,stroke:#16a34a,stroke-width:1.5px,color:#0b3d1f
    classDef final   fill:#ede9fe,stroke:#7c3aed,stroke-width:1.5px,color:#3b0764
    classDef refusal fill:#fee2e2,stroke:#dc2626,stroke-width:1.5px,color:#7f1d1d
    classDef hub     fill:#fef3c7,stroke:#d97706,stroke-width:2px,color:#78350f

    subgraph Before["Before close"]
        SUB(["Student submits"]) --> REV["Revision 1 saved, SUBMITTED"]
        REV --> AIQ["AI grades the revision"]
        AIQ -.->|"AI_FAILED, queued"| AIQ2["Background re-grade"]
        AIQ2 --> AIQ
        AIQ -.->|"AI_NOT_GRADEABLE"| NG(["No grade recorded"])
        AIQ -->|"graded"| OVR{"Manual grade active?"}
        OVR -->|"no, AI_GRADE_APPLIED"| EFF
        OVR -->|"yes, MANUAL_OVERRIDE_KEPT"| EFF

        EFF{{"Effective grade: manual if set, else AI"}}
        EFF --> ACT(["Grader or student action"])

        ACT -->|"manual grade"| VAL{"Within 0 to points?"}
        VAL -->|"MANUAL_GRADE_APPLIED"| EFF
        VAL -.->|"INVALID_GRADE"| EFF

        ACT -->|"Use AI grade"| UAG{"Manual grade active?"}
        UAG -->|"MANUAL_OVERRIDE_CLEARED"| EFF
        UAG -->|"no AI grade yet, queued"| AIQ
        UAG -.->|"NO_MANUAL_OVERRIDE"| EFF

        ACT -->|"AI re-grade request"| AIQ

        ACT -->|"student resubmits"| CHG{"Content changed?"}
        CHG -->|"REVISION_CREATED"| NEWREV["Next revision, its AI grade cleared"]
        NEWREV -->|"manual grade carries over, MANUAL_OVERRIDE_KEPT_BY_REVISION"| AIQ
        CHG -.->|"CONTENT_UNCHANGED"| EFF

        ACT -->|"student petitions"| PET{"Manual grade active?"}
        PET -.->|"NO_MANUAL_OVERRIDE"| EFF

        ACT -.->|"older revision, STALE_REVISION 409"| STALE(["Nothing saved"])
    end

    PET -->|"REVIEW_OPENED"| EV
    EFF ==>|"teacher closes"| CLOSE

    subgraph Close["Close, teacher only, no reopen"]
        CLOSE["POST close"]
        CLOSE -.->|"not a teacher"| NP(["NOT_PERMITTED"])
        CLOSE -.->|"closing again"| AC(["ASSIGNMENT_CLOSED"])
        CLOSE --> C1["Lock submissions, close, clear AI queue"]
        C1 --> C2["FINALIZED per submission"]
        C2 --> C3["Copy grades to the gradebook"]
        C3 --> C6(["ASSIGNMENT_FINALIZED"])
        C6 -.->|"submits, edits, AI, overrides"| LC(["ASSIGNMENT_CLOSED 409"])
    end

    C6 ==>|"teacher opens a review or student petitions"| OPEN

    subgraph Reviews["Reviews and petitions"]
        OPEN["Open with a reason: REGRADE_REQUEST, SIMILARITY_CHECK, PETITION"]
        OPEN -.->|"guard failed"| GRD(["REASON_REQUIRED, REVIEW_REQUIRES_CLOSE, REVIEW_ALREADY_OPEN"])
        OPEN -->|"REVIEW_OPENED"| EV["Evidence: notes, AI re-evaluation, identical check"]
        EV --> DEC{"Teacher decides"}
        DEC -.->|"RATIONALE_REQUIRED, DECISION_REQUIRED"| EV
        DEC -->|"NO_CHANGE"| NC(["Grade kept, REVIEW_NO_CHANGE"])
        DEC -->|"ADJUST"| AVAL{"Within 0 to points?"}
        AVAL -.->|"INVALID_GRADE, review stays open"| EV
        AVAL -->|"valid"| CLOSED{"Assignment closed?"}
        CLOSED -->|"yes, AUTHORIZED_CORRECTION"| GC(["Gradebook updated, GRADE_CORRECTED"])
        CLOSED -->|"no, MANUAL_OVERRIDE_SET"| PRE(["MANUAL_GRADE_APPLIED"])
        GC -->|"another review"| OPEN
        NC -.->|"deciding again, REVIEW_NOT_OPEN"| DEC
    end

    PRE --> EFF

    class AIQ,AIQ2,OVR,NG ai
    class SUB,REV,ACT,VAL,UAG,CHG,NEWREV,PET,OPEN,EV,DEC,AVAL,CLOSED,NC,GC,PRE manual
    class CLOSE,C1,C2,C3,C6 final
    class STALE,NP,AC,LC,GRD refusal
    class EFF hub
```

### Resubmitting after a manual grade

A resubmission, whether an edit or a new submit for the same assignment (`AssignmentSubmissionHistoryService`), is a new revision of the same submission, and the manual grade stays on it. The AI grades the new content in the background and saves its grade next to the manual one (`MANUAL_OVERRIDE_KEPT`), so the grader can compare them, but students keep seeing the manual grade. The history records `REVISED` followed by `MANUAL_OVERRIDE_KEPT_BY_REVISION` at the new revision.

To get the new revision looked at, the student petitions. Before close a student can petition only a manual grade, because an AI grade already follows every revision. After close they can petition any grade. A teacher decides a petition like any other review:

- `NO_CHANGE` keeps the grade.
- `ADJUST` before close sets a new manual grade (`MANUAL_GRADE_APPLIED`). The gradebook is written at close.
- `ADJUST` after close is an `AUTHORIZED_CORRECTION` (`GRADE_CORRECTED`) and updates the gradebook.

A grader can also act on the new revision without a petition: give a new grade, or pick "Use AI grade" to switch to the AI's grade for that revision.

### Rules

- The effective grade (`grade`) is `manualGrade` while `manualOverride` is set, otherwise `aiGrade`.
- `aiGrade` is kept while overridden. It is saved but not effective.
- A manual grade carries over to new revisions. Only a grader removes it.
- Every grading write names its revision. A write for an older revision is refused with `STALE_REVISION` (409), and nothing is saved.
- Only a teacher can close, and there is no reopen. After close, submissions, edits, AI grades (late results included), overrides and re-grade requests are refused with `ASSIGNMENT_CLOSED` (409).
- An AI re-evaluation during a review is stored on the review only and never changes the grade.
- A submission has at most one open review at a time, whether a teacher opened it or a student petitioned.

## AI scoring policy

The six final AI bands are **0.90, 0.88, 0.85, 0.77, 0.66, and 0.55**, scaled to
assignment points and rounded to two decimal places. They replace four-band rounding.

| Band | Meaning | Minimum meaningful work attempted |
| --- | --- | --- |
| 0.90 | Exemplar: exceptional understanding and execution, without meaningful mistakes; no optional extensions required | 100% |
| 0.88 | Complete: required understanding demonstrated; small imperfections allowed | 95% |
| 0.85 | Mostly complete: meaningful errors or omissions remain | 90% |
| 0.77 | Partial understanding: substantial requirements incomplete or incorrect | 70% |
| 0.66 | Minimal understanding: significant gaps remain | 50% |
| 0.55 | No meaningful attempt, unchanged starter code, irrelevant or entirely incorrect work | No minimum |

Attempt thresholds cap eligibility; they do not guarantee a grade. Even 100% attempted
work can receive 0.55 when entirely incorrect. Correctness is measured against the full
requirements, not the 90% final-grade ceiling. Retries and incremental completion are
encouraged, and length or writing style is not evidence of commitment or motivation.

One model request returns a proposed normalized `grade`, `components` (exact server-owned
`component` identifiers plus `attempted` and `earned` fractions from 0 to 1), and concise
`understanding`, `execution`, `engagement`, `rationale`, and `nextStep` text. Each text field
is required and limited to 240 characters. The legacy score/quality/feedback provider
contract is no longer accepted. This is an internal provider-contract change; public
submission API shapes remain unchanged.

`AiRubricAssessment` rejects missing/duplicate/unknown components, invalid fractions,
earned work exceeding attempted work, and unsupported grades. It calculates weighted
attempted/earned percentages using only assignment-owned weights. A proposed band the
weighted attempted work isn't eligible for is lowered to the highest band it is eligible
for (and work with no earned credit to 0.55), never raised, and the summary says so; the
AI often over-estimates on weighted assignments with little visible evidence, and
rejecting those replies left the work ungraded. The prompt lists each component's identifier
in quotes (`- "Hack #1" (weight 20.0): ...`); a reply that names a component by its whole
prompt line still counts when it starts with exactly one identifier followed by a non-letter,
non-digit (`Hack #10` never counts as `Hack #1`). Unquoted, Gemini returned the whole line,
and every weighted assignment whose hack headings end in "): Title" failed to grade.
For an assignment without component weights, one `Assignment` component represents 100%;
no MCQ/FRQ/code weights are invented. Eligibility is checked before display rounding.
Malformed configured weights leave work ungraded rather than redistributing its weight.

Component assessments are explicitly labeled AI judgments, **not verified test results**.
Spring computes totals but does not claim deterministic MCQ/code correctness. Trusted
objective evidence orchestration and analytics-based effort scoring are future work.
The existing AI summary/feedback fields retain the two percentages, final normalized
band, all qualitative assessments, next learning step, and component assessments.
Existing AI-quality ratings remain 2–4, derived from the selected band.

Generated rubrics carry `AI scoring policy: six-bands-v2` and require all six scaled
tiers. Old rubrics refresh in existing grading flows, with the current default used
until ready. Deployment does not bulk-regrade history or replace manual overrides.
Existing revision and closure guards protect every grade write.

Groq response budgets account for the expanded output: normal `512 + 96 × components`,
compact `384 + 48 × components`, with at least one component and the existing 800-token
ceiling. If compact output cannot fit, Groq is skipped and operational fallback continues.
Explicit truncation remains a failure. No provider response may omit required assessments.

An explicitly versioned Gist URL is fetched at that exact revision; a missing revision
never falls back to latest. Legacy unversioned URLs retain latest-content behavior, so
their submitted-time content cannot be guaranteed. Capturing immutable revisions for
new submissions is a separate follow-up. No cross-revision evidence or analytics is added.

No database migration, public API change, new required environment variable, Pages
frontend change, or overnight-hours change is needed for this update.

### Student site links

A link to a page on a student's site (`<name>.github.io` or `<name>.opencodingsociety.com`)
is graded from the page's text without scripts or styles (`AssignmentAiGradingService.pageText`).
Lessons with a Game Runner keep their code in a module script (`const defaultCode = `...`.trim()`
from Pages' `_includes/runners/game.html`), so `gameRunners` adds each runner's code and the
level files its `gameLevelClasses` lists, resolved through the page's import map (`@assets/`)
and read only from the page's own host. Shared engine imports aren't levels and are left out;
a level that can't be read is marked as such and doesn't stop the grade. Caps: 3 runners,
8 level files, 8,000 characters a file, 40,000 in all.

A page that only redirects (a content script that does nothing but `location.replace(...)` or
set `location`, as the lessons' root `index.md` does, or a meta refresh) is graded from the page
it leads to on the same site, once, and the AI is told where the submitted page leads; when the
target can't be read, the redirect alone is sent. A page without a Game Runner whose content has
inline scripts that draw on a canvas (`getContext(`) sends those scripts (up to 3, 30,000
characters), since those are games written straight into the page; the template's own scripts
in the content don't draw and stay out. Test: `AssignmentAiGradingGameRunnerTest`.

## Provider fallback

`AiGradingRouter` uses the first **valid** answer. It uses the same order for grading,
rubrics, hints, chat, reviews and other text generation.

| Request | Provider order |
| --- | --- |
| Live action: submit or revise outside the night window, AI Regrade, individual Grade now, review evaluation, teacher creating or regenerating a rubric | Requester's Gemini → requester's Groq → OCS Intelligence → system Gemini → system Groq |
| No personal keys, scheduled work, automatic rubrics, daytime queue, night pass, bulk repair or FRQ batch | OCS Intelligence → system Gemini → system Groq |

The requester is the authenticated person acting now, not the submission owner, group or a
user ID in a request body. This also applies to [teacher-requested similarity scans](similarity-scan.md).
`generate(prompt, requester, readAnswer)` takes **null** for system work, even if a teacher
clicked **Run queue now** or **Run night pass now**. Neither batch reads anyone's personal keys.

Missing or disabled options and duplicate credentials are skipped. Bad keys, depleted credits
(402), rate limits, timeouts, capacity limits, truncated answers and invalid assessments
advance to the next option. Explicit safety refusals and interruptions stop the request.
Rubrics use plain text, not grading JSON; a missing Google rubric model (404) still gets the
alternate Gemini model. The caller validates each answer, including each house model's
answer, before any grade write. Retries share the original revision and cannot displace a
manual override. If every option fails, the submission stays saved.

Under **AI queue → Night grading**, select **OCS Intelligence** and a primary model to use
the school's server. Another configured house server occupies the same slot. The schedule
controls automatic passes, not model availability. Interactive house requests share the
task's existing timeout across primary, optional backup and JSON-mode retry. Background requests use
the configured house timeout per request. Cloud attempts have their own timeouts, so a
full route can take longer. Every request logs one `AI route` line naming who answered it, or
that none did, with each step's skip reason or outcome in order (`docker compose logs web | grep 'AI route'`).
See [provider diagnostics](personal-ai-keys.md#targeted-diagnostics).

## Night grading

`AssignmentNightGradingService` owns automatic grading during the night window (default
22:00 to 06:00 America/Los_Angeles).

| Path | During the window |
| --- | --- |
| Night run | Uses only school providers, one item at a time: queued submissions (`needs_ai_regrade`), never AI-graded submissions, then open assignments without a ready rubric. |
| 5-minute daytime queue, "Run queue now" | Wait until the window closes. |
| Student submits (`autoGrade`), rubric requests after auto-create | Defer to the night run. |
| Grade now, AI Regrade, review AI evaluation | Remain interactive and try the requester's keys first. |

If the house server is down or not configured, the run still proceeds with system Gemini
and system Groq. That fallback can consume school quota. The queue shows the active run
regardless of which provider answers. Scheduled passes try each submission once per night;
a manual pass starts a new set of attempts. If an assignment rubric cannot be generated,
the night run grades against the current default rubric. `SubmissionAiGrader` and
`SubmissionGradingService` enforce the usual revision, closure and manual-grade rules.

- `aiconnections/AiHouseModelClient` speaks the OpenAI-compatible API (`{url}/chat/completions`, `{url}/models`) that Ollama, vLLM and llama.cpp serve. It tries the primary model, then the backup; strips Qwen `<think>` blocks; and after a failed connection skips the server for 10 minutes.
- `aiconnections/AiHouseSettingsRepository` holds the settings in `ai_house_settings` (name/value rows). A value saved on the page wins; otherwise these `.env` keys apply: `AI_HOUSE_PRESET` (for example `OCS_INTELLIGENCE`, the school's models at `https://ai.opencodingsociety.com/v1`), `AI_HOUSE_URL`, `AI_HOUSE_MODELS` (`primary,backup`), `AI_HOUSE_API_KEY`, `AI_HOUSE_TIMEOUT_SECONDS` (900), `NIGHT_GRADING_ENABLED`, `NIGHT_GRADING_START`, `NIGHT_GRADING_END`, `NIGHT_GRADING_ZONE`. A saved API key is encrypted with `AI_KEY_ENCRYPTION_KEY` and never returned.
- The **Night grading** tab on `/mvc/synergy/ai-queue` shows the status and has a "Run night pass now" button. Admins edit the settings there: the model server dropdown comes from `AiHouseSettingsRepository.Preset` (its URL is a default the admin can edit, since in Docker `localhost` is the container), and the model dropdowns fill from the server's model list when the tab opens, the server or URL changes, or **Test connection** is clicked. When the GPU box is ready, add a preset line with its URL and models and it appears in the dropdown. Teachers see the settings read-only.

## REST operations

Every route requires a signed-in account.

| Method | Route | Who | Request | Response |
| --- | --- | --- | --- | --- |
| POST | `/api/submissions/grade/{id}?grade&feedback&revision` | grader | | `GradingResponse` |
| DELETE | `/api/submissions/grade/{id}?revision` | grader | | `GradingResponse` |
| POST | `/api/submissions/ai-grade/{id}` | grader | | `GradingResponse` |
| POST | `/api/submissions/submit/{assignmentId}` | submitter | `SubmitAssignmentDto` | submission; a resubmit revises the existing one |
| PUT | `/api/submissions/{id}` | submitter | multipart content | submission |
| GET | `/api/submissions/{id}/grading-history` | grader or submitter | | `GradingHistoryResponse` |
| POST | `/api/assignments/{id}/close` | teacher | | `ClosureResponse` |
| POST | `/api/grade-reviews/submission/{id}` | teacher | `OpenReviewRequest` | `ReviewResponse` |
| POST | `/api/grade-reviews/submission/{id}/petition` | submitter | `PetitionRequest` | `PetitionResponse` |
| GET | `/api/grade-reviews/submission/{id}/petitions` | submitter | | list of `PetitionView` |
| GET | `/api/grade-reviews/submission/{id}` | teacher | | list of `ReviewView` |
| GET | `/api/grade-reviews/assignment/{id}/open` | teacher | | list of `ReviewView` |
| PUT | `/api/grade-reviews/{reviewId}/evidence` | teacher | `EvidenceRequest` | `ReviewResponse` |
| POST | `/api/grade-reviews/{reviewId}/ai-evaluation` | teacher | | `ReviewResponse` |
| POST | `/api/grade-reviews/{reviewId}/similarity` | teacher | | `ReviewResponse` |
| POST | `/api/grade-reviews/{reviewId}/decision` | teacher | `DecisionRequest` | `ReviewResponse` |
| GET | `/api/night-grading/status` | signed in | | `Status` |
| POST | `/api/night-grading/run-now` | teacher | | `StartResult` (202 started, 409 busy) |
| GET | `/api/night-grading/settings` | teacher | | settings, presets, `canEdit` |
| PUT, DELETE | `/api/night-grading/settings` | admin | `Changes` / none (reset to `.env`) | settings |
| POST | `/api/night-grading/settings/test-connection` | admin | `ConnectionTest` | `ModelList` |
| POST | `/api/night-grading/settings/test-prompt` | admin | | model and elapsed time |

`PetitionView` shows the student their message, the decision and its rationale, but not the teacher's evidence, AI re-evaluation or similarity matches.

Test the routes with the VS Code REST Client and [`api/grading.http`](../api/grading.http). It uses `baseUrl`, `adminUid` and `adminPassword` like the other `.http` files, plus `studentUid` and `studentPassword`, all set in the Git-ignored `.vscode/settings.json`. It works on a throwaway `[TEST]` assignment, closes it, and deletes it at the end.

## Persistence and concurrency

- The content and grading columns of `AssignmentSubmission` are mapped `updatable = false`. Never set them on an entity and `save()`; `SubmissionGradingService` changes them with the conditional UPDATEs in `AssignmentSubmissionJPA`.
- Each write takes the row lock first (`lockForGrading`, a no-op UPDATE), because SQLite has no `SELECT ... FOR UPDATE` and a read-then-write transaction fails there with `SQLITE_BUSY`. Close locks the assignment's submissions and then the assignment, the same order every grading path uses.
- Don't save a new `GenerationType.AUTO` entity after taking a lock: its id comes from a sequence table on another connection, which on SQLite waits on that lock. That's why `FinalGradeTransfer` runs after the close or decision commits.
- The table initializers run before the other startup runners. `AssignmentSubmissionTableInitializer` also sorts grades saved before these columns existed into manual or AI, once. When you add a field to one of the entities, add its column to that table's initializer too.
- `SubmissionGradeEventEntity.Type.MANUAL_OVERRIDE_RELEASED_BY_REVISION` stays for history rows written before manual grades carried over to new revisions.

## Tests

`./mvnw test -Dtest='Submission*Test,Grad*Test,Assignment*Test,TableSchemaTest'` runs the grading tests. `SubmissionGradingPersistenceTest` runs the rules, petitions and races against a real SQLite file. Each `*TableInitializerTest` builds its table in an in-memory SQLite database, including from the older shapes of the table. In Pages, `node --test tests/test_submission_grading.mjs` covers the shared grading module.
