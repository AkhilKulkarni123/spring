package com.open.spring.mvc.assignments;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.hibernate.Hibernate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.groups.Groups;
import com.open.spring.mvc.groups.Submitter;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * Runs one similarity scan: collects each submitter's latest submission, reads and normalizes it,
 * keeps the closest pairs by shingle similarity and asks the AI about each through the grading
 * path (SimilarityAiJudge). Called on SimilarityScanRunner's thread. Like AI grading it never logs submission
 * text or the AI's reply, only ids, counts and exception class names.
 */
@Component
class SimilarityScanJob {

    private static final Logger logger = LoggerFactory.getLogger(SimilarityScanJob.class);

    /** A latest submission whose text could be read, ready to compare. */
    record Compared(AssignmentSubmission submission, String name, String text, Set<String> shingles) {
    }

    private final SimilarityScanJpaRepository scans;
    private final SimilarityFlagJpaRepository flags;
    private final AssignmentSubmissionJPA submissions;
    private final AssignmentAiGradingService textReader;
    private final PersonJpaRepository people;
    private final SimilarityAiJudge judge;
    private final double threshold;
    private final int maxAiPairs;

    SimilarityScanJob(SimilarityScanJpaRepository scans, SimilarityFlagJpaRepository flags,
            AssignmentSubmissionJPA submissions, AssignmentAiGradingService textReader,
            PersonJpaRepository people, SimilarityAiJudge judge,
            @Value("${similarity.prefilter-threshold:0.3}") double threshold,
            @Value("${similarity.max-ai-pairs:40}") int maxAiPairs) {
        this.scans = scans;
        this.flags = flags;
        this.submissions = submissions;
        this.textReader = textReader;
        this.people = people;
        this.judge = judge;
        this.threshold = threshold;
        this.maxAiPairs = maxAiPairs;
    }

    void run(long scanId) {
        SimilarityScanEntity scan = scans.findById(scanId).orElse(null);
        if (scan == null) {
            return;
        }
        long started = System.nanoTime();
        // AiGradingRouter tags its log lines with this id; it reads "similarity:<scan>" here.
        MDC.put("aiSubmissionId", "similarity:" + scanId);
        try {
            compare(scan);
        } catch (RuntimeException e) {
            // The message can carry student text or provider output.
            logger.warn("Similarity scan failed scan={} failureType={}", scanId, e.getClass().getSimpleName());
            finish(scan, SimilarityScanEntity.Status.FAILED, "SCAN_ERROR");
        } finally {
            MDC.remove("aiSubmissionId");
        }
        logger.info("Similarity scan finished scan={} status={} compared={} sentToAi={} skipped={} elapsedMs={}",
                scanId, scan.getStatus(), scan.getSubmissionsCompared(), scan.getPairsSentToAi(),
                scan.getPairsSkipped(), (System.nanoTime() - started) / 1_000_000);
    }

    private void compare(SimilarityScanEntity scan) {
        List<AssignmentSubmission> latest = latestPerSubmitter(submissions.findByAssignmentId(scan.getAssignmentId()));
        List<Compared> compared = latest.size() < 2 ? List.of() : readAll(latest);
        scan.setSubmissionsCompared(compared.size());
        scan.setSubmissionsUnreadable(latest.size() < 2 ? 0 : latest.size() - compared.size());
        if (compared.size() < 2) {
            finish(scan, SimilarityScanEntity.Status.DONE, null);
            return;
        }
        List<SimilarityPrefilter.Candidate> candidates = SimilarityPrefilter.select(
                compared.stream().map(Compared::shingles).toList(), threshold, maxAiPairs);
        scan.setPairsSentToAi(candidates.size());
        scans.save(scan);
        // An explicit scan keeps its initiator across the worker handoff; a deleted account leaves only school providers.
        Person teacher = scan.getStartedById() == null ? null : people.findById(scan.getStartedById()).orElse(null);
        String failure = askAi(scan, compared, candidates, teacher);
        finish(scan, failure == null ? SimilarityScanEntity.Status.DONE : SimilarityScanEntity.Status.FAILED, failure);
    }

    /**
     * Each submitter's latest work: the highest revision, then the newest row, since older data can
     * hold more than one row per submitter. A group is one submitter, whichever member handed it in.
     */
    static List<AssignmentSubmission> latestPerSubmitter(Collection<AssignmentSubmission> all) {
        Map<Long, AssignmentSubmission> latest = new LinkedHashMap<>();
        Comparator<AssignmentSubmission> newer = Comparator
                .comparingInt(AssignmentSubmission::currentRevision)
                .thenComparing(AssignmentSubmission::getId, Comparator.nullsFirst(Comparator.naturalOrder()));
        for (AssignmentSubmission submission : all) {
            Submitter submitter = submission.getSubmitter();
            if (submitter == null || submitter.getId() == null) {
                continue;
            }
            latest.merge(submitter.getId(), submission, (kept, next) -> newer.compare(next, kept) > 0 ? next : kept);
        }
        return new ArrayList<>(latest.values());
    }

    /** A person's name or a group's name, as the Submissions page shows them. */
    static String displayName(Submitter submitter) {
        Object unproxied = Hibernate.unproxy(submitter);
        if (unproxied instanceof Person person) {
            return person.getName();
        }
        return unproxied instanceof Groups group ? group.getName() : null;
    }

    private List<Compared> readAll(List<AssignmentSubmission> latest) {
        List<Compared> compared = new ArrayList<>();
        for (AssignmentSubmission submission : latest) {
            Optional<String> raw;
            try {
                raw = textReader.readSubmissionText(submission);
            } catch (Exception e) {
                logger.info("Similarity scan could not read submission={} failureType={}", submission.getId(),
                        e.getClass().getSimpleName());
                raw = Optional.empty();
            }
            String text = SimilarityText.normalize(raw.orElse(""));
            if (!text.isEmpty()) {
                compared.add(new Compared(submission, displayName(submission.getSubmitter()), text,
                        SimilarityPrefilter.shingles(SimilarityText.tokens(text))));
            }
        }
        return compared;
    }

    /**
     * Stores a flag for each pair judged similar. Returns AI_UNAVAILABLE when the router found no AI
     * route that answers: it has already tried every one, so the remaining pairs would fail too.
     */
    private String askAi(SimilarityScanEntity scan, List<Compared> compared,
            List<SimilarityPrefilter.Candidate> candidates, Person teacher) {
        int skipped = 0;
        for (SimilarityPrefilter.Candidate candidate : candidates) {
            Compared a = compared.get(candidate.a());
            Compared b = compared.get(candidate.b());
            try {
                Optional<SimilarityAiJudge.Verdict> verdict = judge.judge(teacher, a.text(), b.text());
                if (verdict.isEmpty()) {
                    skipped++;
                } else if (verdict.get().similar()) {
                    flags.save(flag(scan, a, b, candidate.similarity(), verdict.get()));
                }
            } catch (AiProviderFailure e) {
                logger.warn("Similarity scan found no AI route scan={} httpStatus={}", scan.getId(), e.getHttpStatus());
                scan.setPairsSkipped(skipped + 1);
                return "AI_UNAVAILABLE";
            }
        }
        scan.setPairsSkipped(skipped);
        return null;
    }

    private static SimilarityFlagEntity flag(SimilarityScanEntity scan, Compared a, Compared b, double similarity,
            SimilarityAiJudge.Verdict verdict) {
        SimilarityFlagEntity flag = new SimilarityFlagEntity();
        flag.setScanId(scan.getId());
        flag.setSubmissionAId(a.submission().getId());
        flag.setSubmissionBId(b.submission().getId());
        flag.setSubmitterAName(a.name());
        flag.setSubmitterBName(b.name());
        flag.setRevisionA(a.submission().currentRevision());
        flag.setRevisionB(b.submission().currentRevision());
        flag.setScore(verdict.score());
        flag.setPrefilterSimilarity(Math.round(similarity * 1000) / 1000.0);
        flag.setReason(verdict.reason());
        flag.setTextA(a.text());
        flag.setTextB(b.text());
        return flag;
    }

    private void finish(SimilarityScanEntity scan, SimilarityScanEntity.Status status, String errorCode) {
        scan.setStatus(status);
        scan.setErrorCode(errorCode);
        scan.setFinishedAt(LocalDateTime.now());
        scans.save(scan);
    }
}
