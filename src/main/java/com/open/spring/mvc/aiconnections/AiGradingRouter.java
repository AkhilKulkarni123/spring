package com.open.spring.mvc.aiconnections;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.open.spring.mvc.person.Person;

/** One provider order for grading, rubrics, chat and other text generation. */
@Service
public class AiGradingRouter {
    private static final Logger logger = LoggerFactory.getLogger(AiGradingRouter.class);

    private enum Source { PERSONAL, HOUSE, SYSTEM }
    private record Step(Source source, AiProvider provider) {
        String label() {
            String name = source.name().toLowerCase(Locale.ROOT);
            return provider == null ? name : name + "/" + provider;
        }
    }
    private static final List<Step> ORDER = List.of(
            new Step(Source.PERSONAL, AiProvider.gemini),
            new Step(Source.PERSONAL, AiProvider.groq),
            new Step(Source.HOUSE, null),
            new Step(Source.SYSTEM, AiProvider.gemini),
            new Step(Source.SYSTEM, AiProvider.groq));

    private final AiConnectionService connections;
    private final AiProviderClient client;
    private final AiHouseModelClient house;
    private final String systemGeminiKey;
    private final String systemGroqKey;

    @Autowired
    public AiGradingRouter(AiConnectionService connections, AiProviderClient client, AiHouseModelClient house,
            @Value("${gemini.api.key:}") String systemGeminiKey,
            @Value("${groq.api.key:${GROQ_API_KEY:}}") String systemGroqKey) {
        this.connections = connections;
        this.client = client;
        this.house = house;
        this.systemGeminiKey = systemGeminiKey;
        this.systemGroqKey = systemGroqKey;
    }

    public AiGradingRouter(AiConnectionService connections, AiProviderClient client,
            String systemGeminiKey, String systemGroqKey) {
        this(connections, client, null, systemGeminiKey, systemGroqKey);
    }

    /** Synchronous requests only. Neither a target UID nor a submitted profile selects the keys. */
    public String generateForCurrentUser(AiPrompt prompt) {
        return generateForCurrentUser(prompt, Function.identity());
    }

    public <T> T generateForCurrentUser(AiPrompt prompt, Function<String, T> readAnswer) {
        return generate(prompt, connections.currentRequester(), readAnswer);
    }

    public String generate(AiPrompt prompt, Person requester) {
        return generate(prompt, requester, Function.identity());
    }

    /**
     * Pass the authenticated requester for a live action, null for system and backlog work.
     * The reader checks each answer before it wins. It may throw InvalidAnswer to try the next
     * provider; writes must happen only after this method returns. Each call logs one "AI route"
     * line naming the provider that answered, or that none did, with every step in order.
     */
    public <T> T generate(AiPrompt prompt, Person requester, Function<String, T> readAnswer) {
        String task = prompt.kind().name().toLowerCase(Locale.ROOT);
        String submission = MDC.get("aiSubmissionId");
        String context = submission == null ? "task=" + task : "submission=" + submission;
        Long requesterId = requester == null ? null : requester.getId();
        Route route = new Route("task=" + task + (submission == null ? "" : " submission=" + submission)
                + " mode=" + (requesterId == null ? "system" : "live"));
        Map<AiProvider, String> attempted = new EnumMap<>(AiProvider.class);
        AiProviderFailure last = null;
        for (Step step : ORDER) {
            if (step.source() == Source.PERSONAL && requesterId == null) continue;
            AiProvider provider = step.provider();
            String target = "source=" + step.source().name().toLowerCase(Locale.ROOT)
                    + (provider == null ? "" : " provider=" + provider);
            Supplier<T> request;
            if (step.source() == Source.HOUSE) {
                if (house == null || !house.isAvailable()) {
                    String reason = house != null && house.downUntil() != null ? "server_unreachable" : "model_unconfigured";
                    route.skipped(step, reason);
                    logger.debug("AI provider skipped {} {} reason={}", context, target, reason);
                    continue;
                }
                request = () -> house.generate(prompt, requester != null, reply -> readAnswer.apply(reply.text()));
            } else {
                boolean configured = client.isConfigured(provider);
                String key = configured ? credential(step, requesterId) : null;
                GroqOutputBudget budget = provider == AiProvider.groq && prompt.kind() == AiPrompt.Kind.GRADING
                        ? GroqOutputBudget.forHackCount(prompt.hackCount()) : null;
                String skip = !configured ? "model_unconfigured"
                        : key == null || key.isBlank() ? "key_missing"
                        : budget != null && !budget.fits() ? "output_budget_exceeded"
                        : key.equals(attempted.put(provider, key)) ? "duplicate_credential" : null;
                if (skip != null) {
                    route.skipped(step, skip);
                    logger.debug("AI provider skipped {} {} reason={}", context, target, skip);
                    continue;
                }
                if (budget != null) {
                    logger.debug("AI provider budget {} {} tokens={} compact={}",
                            context, target, budget.maxCompletionTokens(), budget.compact());
                }
                request = () -> readAnswer.apply(client.generate(provider, key, prompt));
            }
            long started = System.nanoTime();
            logger.debug("AI provider request started {} {}", context, target);
            try {
                T answer = request.get();
                logger.debug("AI provider response received {} {} elapsedMs={}",
                        context, target, (System.nanoTime() - started) / 1_000_000);
                route.answered(step, started);
                return answer;
            } catch (AiProviderFailure e) {
                logger.debug("AI provider attempt failed {} {} httpStatus={} fallback={} failureType={}",
                        context, target, e.getHttpStatus(), e.isOperational(), e.getClass().getSimpleName());
                route.failed(step, e, started);
                if (!e.isOperational()) {
                    route.stopped("stopped");
                    throw e;
                }
                last = e;
            } catch (RuntimeException e) {
                route.failed(step, e, started);
                route.stopped("error");
                throw e;
            }
        }
        route.stopped("exhausted");
        if (last instanceof AiProviderFailure.InvalidAnswer) throw last;
        throw new AiProviderFailure(true, switch (prompt.kind()) {
            case GRADING -> "No configured AI credential could complete grading. Your submission remains saved for review.";
            case RUBRIC -> "No configured AI provider could generate the rubric.";
            default -> last == null ? "AI is not configured on the server." : "No configured AI provider could answer.";
        }, last == null ? 0 : last.getHttpStatus());
    }

    /**
     * The steps one request took, logged once at the end: INFO when the first provider tried
     * answered, WARN when any attempt failed or none answered. Never holds keys, prompts,
     * answers or exception messages.
     */
    private static final class Route {
        private final String header;
        private final long started = System.nanoTime();
        private final List<String> path = new ArrayList<>();
        private boolean attemptFailed;

        Route(String header) {
            this.header = header;
        }

        void skipped(Step step, String reason) {
            path.add(step.label() + ":" + reason);
        }

        void answered(Step step, long since) {
            path.add(step.label() + ":ok(" + elapsedMs(since) + "ms)");
            write(attemptFailed, "served by=" + step.label());
        }

        void failed(Step step, RuntimeException failure, long since) {
            attemptFailed = true;
            String outcome = failure instanceof AiProviderFailure.InvalidAnswer ? "invalid_answer"
                    : !(failure instanceof AiProviderFailure provider) ? failure.getClass().getSimpleName()
                    : provider.getHttpStatus() > 0 ? "http_" + provider.getHttpStatus() : "failed";
            path.add(step.label() + ":" + outcome + "(" + elapsedMs(since) + "ms)");
        }

        /** Nothing answered: exhausted, stopped by a non-retryable failure, or an unexpected error. */
        void stopped(String result) {
            write(true, result);
        }

        private void write(boolean warn, String result) {
            if (warn) {
                logger.warn("AI route {} result={} elapsedMs={} path={}", header, result, elapsedMs(started), path);
            } else {
                logger.info("AI route {} result={} elapsedMs={} path={}", header, result, elapsedMs(started), path);
            }
        }

        private static long elapsedMs(long since) {
            return (System.nanoTime() - since) / 1_000_000;
        }
    }

    private String credential(Step step, Long requesterId) {
        if (step.source() == Source.PERSONAL) {
            return connections.credential(requesterId, step.provider()).orElse(null);
        }
        return switch (step.provider()) {
            case gemini -> systemGeminiKey;
            case groq -> systemGroqKey;
        };
    }
}
