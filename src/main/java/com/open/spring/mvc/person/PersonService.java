package com.open.spring.mvc.person;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class PersonService {
    private static final Pattern RESULT = Pattern.compile(
            "(?s)Score:\\s*((?:[0-8](?:\\.\\d+)?|9(?:\\.0+)?)\\s*/\\s*9)\\s+Comments:\\s*(\\S.*)");
    private final PersonJpaRepository repository;
    private final AiGradingRouter router;

    private record GradingTask(Person person, String questionUrl, String submissionUrl) {}
    private record FrqGrade(String score, String comments) {}

    /** A batch always uses system providers, even when a teacher starts it. */
    public void gradeAllPending() {
        Queue<GradingTask> taskQueue = new ArrayDeque<>();
        for (Person p : repository.findAll()) {
            List<Map<String, Object>> grades = p.getGradesJson();
            if (grades == null) continue;
            for (Map<String, Object> entry : grades) {
                if (entry != null && entry.get("assignment") instanceof String questionUrl
                        && entry.get("submission") instanceof String submissionUrl
                        && questionUrl.startsWith("http") && submissionUrl.startsWith("http")) {
                    taskQueue.add(new GradingTask(p, questionUrl, submissionUrl));
                }
            }
        }

        while (!taskQueue.isEmpty()) {
            GradingTask task = taskQueue.poll();
            try {
                FrqGrade grade = grade(task.questionUrl(), task.submissionUrl());
                appendToCsv(task.person(), task.questionUrl(), grade);
            } catch (AiProviderFailure | IOException e) {
                log.warn("FRQ batch item failed failureType={}", e.getClass().getSimpleName());
                if (Thread.currentThread().isInterrupted()) return;
            }
        }
    }

    private FrqGrade grade(String questionUrl, String submissionUrl) {
        String prompt = String.format("""
                Fetch the full FRQ question text, description, requirements, examples and rubric from:
                %s

                Fetch the student's submitted code from:
                %s

                Extract ONLY the Java code / class implementation from the student page.
                Ignore navigation, reflections, headers, footers, images, unrelated text.

                Grade the extracted code strictly 0–9 according to the question requirements.
                Award partial credit where appropriate.

                Output ONLY this exact format (nothing else):
                Score: X/9
                Comments: [detailed feedback, point-by-point, bugs, suggestions...]
                """, questionUrl, submissionUrl);

        return router.generate(AiPrompt.text(prompt), null, text -> {
            var match = RESULT.matcher(text.strip());
            if (!match.matches()) throw new AiProviderFailure.InvalidAnswer("The AI returned an invalid FRQ score or comments.");
            return new FrqGrade(match.group(1), match.group(2));
        });
    }

    private void appendToCsv(Person p, String assignment, FrqGrade grade) throws IOException {
        String path = "./volumes/grades.csv";
        String name = p.getName() != null ? p.getName() : "";
        String uid = p.getUid();

        String escapedComments = grade.comments()
                .replace("\"", "\"\"")
                .replace("\n", " | ");

        String row = String.format("%s,%s,%s,%s,\"%s\"\n", name, uid, assignment, grade.score(), escapedComments);

        java.nio.file.Path csvPath = Paths.get(path);
        if (!Files.exists(csvPath)) {
            Files.writeString(csvPath, "Name,UID,Assignment,Score,Comments\n");
        }
        Files.writeString(csvPath, row, StandardOpenOption.APPEND);
    }
}