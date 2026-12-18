# Lesson requirements

A teacher assigns chosen students "complete any N lessons from unit U" and reads who has met it. The
Pages Grades system shows it in the Requirements section of `/submissions`.

## Where units come from

`Assignment.unit` (column `unit`, added by `AssignmentTableInitializer`) is a lesson's unit key,
`<topic>:<number>` such as `java:2`. The Pages sync works it out from the lesson page:

- the topic is the page's first `categories` entry that Topics lists as primary
  (`topics_primary.yml`), lowercased: `Java` gives `java`;
- the number is the unit in the title: `2.03 if Statements` and `Unit 2 Quiz` give 2. A year such
  as `2016 FRQ 3` is not a unit.

It is the same key the Grades Teacher Dashboard's "Units & lessons" filter uses (`?unit=java:2`), and
Topics names the units (`topics_units.yml`: Java 1 Using Objects and Methods, 2 Selection and
Iteration, 3 Class Creation, 4 Data Collections). A unit is not tied to a course: most AP Java
lessons are not placed in CSA's weeks through `courses:`, and they still belong to their unit.

Only the Pages sync bot (`ROLE_ASSIGNMENT_SYNC`) sets it, through the existing
`POST /api/assignments/auto-create`, exactly like `teamTeach`:

- `unit` absent: the stored unit is left alone (the browser's own auto-create call never sends it).
- `unit` blank: the unit is cleared. The sync script always sends `unit`, blank for a lesson whose
  title names no unit, so renaming a lesson moves it out of its unit.
- `unit` from anyone but the sync bot: 403, and nothing is saved.

`AssignmentUnits.normalize` trims it (at most 100 characters); requirements use the same rule.
`AssignmentDto.unit` returns it.

## What counts

`LessonRequirementRules.completion` (pure, no database) decides. A lesson counts for a student when:

1. the assignment's `unit` equals the requirement's unit, and
2. it has at least one submission whose submitter is the student, or a group the student belongs to.

Revisions and duplicate rows of one lesson count once. `met` is `completedCount >= requiredCount`;
every lesson that counted is listed, even past the required number. A lesson's `firstSubmittedAt` is
the earliest SUBMITTED event with an actor across the student's rows. A SUBMITTED event without an
actor was recorded later, by the first revision, so it gives no time; rows from before the event log
have none either. Work first submitted after the due date still counts, with `late: true`; a lesson
with no known time is never late.

## Parts

| Type | Responsibility |
| --- | --- |
| `LessonRequirement` | Entity: `lesson_requirement` (UUID id set in Java, times in epoch ms) and the `lesson_requirement_students` join table |
| `LessonRequirementTableInitializer` | Creates both tables when missing (`ddl-auto` is none); never changes existing rows |
| `LessonRequirementJpaRepository` | Requirements, newest first |
| `LessonRequirementRules` | The completion rule and the unit order (by topic, then numbers by value, then names) |
| `LessonRequirementService` | Checks input, stores requirements, reads units and progress |
| `LessonRequirementApiRestController` | HTTP; teachers and admins only, refusals as `{"error": "..."}` |

The lessons of a unit come from `AssignmentJpaRepository.findByUnit` and `countLessonsByUnit`;
first-submission times from `SubmissionGradeEventJpaRepository.findBySubmissionIdInAndType`.

## Routes

All under `/api/lesson-requirements`, teachers and admins only: `SecurityConfig` refuses everyone
else, and so does the controller (401 without a login, 403 for other roles). `permissions.json` lists
the path as `staff`. The global CORS configuration already allows credentialed calls from
`https://pages.opencodingsociety.com`.

| Request | Answer |
| --- | --- |
| `GET /api/lesson-requirements` | `[Requirement]`, newest first |
| `POST /api/lesson-requirements` | 201 `Requirement` |
| `PUT /api/lesson-requirements/{id}` | `Requirement`; replaces every field but the creator |
| `DELETE /api/lesson-requirements/{id}` | 204 |
| `GET /api/lesson-requirements/{id}/progress` | `[Progress]`, by student name |
| `GET /api/lesson-requirements/units` | `[{unit, lessonCount}]`, by topic, then unit number |

POST and PUT take `{unit, requiredCount, dueDate, studentIds}`: `dueDate` is `yyyy-MM-dd`, blank or
null; `studentIds` are Person ids. The first problem is refused with 400: missing unit, a unit with no
lessons, a count below 1 or above the unit's lessons, a bad date, no students, or unknown student
ids. An unknown requirement id is 404.

`Requirement` is `{id, unit, requiredCount, dueDate, createdBy, createdAt, updatedAt, lessonCount,
studentCount, students: [{id, uid, name}]}`.

`Progress` is `{personId, uid, name, completedCount, requiredCount, met, lessons: [{assignmentId,
name, contentUrl, firstSubmittedAt, late}]}`, with `firstSubmittedAt` an ISO local date-time or null.

To choose students, Pages reuses `GET /api/people/search?query=` and `GET /api/groups/search?name=`
(a group's members, for "add the whole class period"); no new endpoint was needed.

## Tests

`./mvnw test -Dtest='LessonRequirement*Test,AssignmentsApiControllerCreatorTest,AssignmentTableInitializerTest,PermissionsPolicyTest'`.
`LessonRequirementPersistenceTest` runs the queries, the join table and progress on real SQLite.
HTTP: [api/lessonrequirements.http](../api/lessonrequirements.http).
