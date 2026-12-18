package com.open.spring.mvc.assignments;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * Runs similarity scans one at a time on a background thread, so a scan never holds a request open
 * and the AI gets one scan's pairs at a time. Remembers which assignments have a
 * scan queued or running, so two clicks can't start two.
 */
@Component
class SimilarityScanRunner implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(SimilarityScanRunner.class);

    private final SimilarityScanJob job;
    private final SimilarityScanJpaRepository scans;
    private final Set<Long> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "similarity-scan");
        thread.setDaemon(true);
        return thread;
    });

    SimilarityScanRunner(SimilarityScanJob job, SimilarityScanJpaRepository scans) {
        this.job = job;
        this.scans = scans;
    }

    /** Claims the assignment; false when one of its scans is already queued or running here. */
    boolean claim(long assignmentId) {
        return active.add(assignmentId);
    }

    void release(long assignmentId) {
        active.remove(assignmentId);
    }

    /** Queues a claimed assignment's scan; the claim is released when it ends. */
    void submit(long assignmentId, long scanId) {
        try {
            executor.execute(() -> {
                try {
                    job.run(scanId);
                } finally {
                    release(assignmentId);
                }
            });
        } catch (RejectedExecutionException e) {
            release(assignmentId);
            throw e;
        }
    }

    /** A scan still RUNNING at startup was cut off by a restart. */
    @Override
    public void run(ApplicationArguments args) {
        try {
            for (SimilarityScanEntity scan : scans.findByStatus(SimilarityScanEntity.Status.RUNNING)) {
                scan.setStatus(SimilarityScanEntity.Status.FAILED);
                scan.setErrorCode("INTERRUPTED");
                scan.setFinishedAt(LocalDateTime.now());
                scans.save(scan);
            }
        } catch (DataAccessException e) {
            logger.warn("Could not close interrupted similarity scans: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
