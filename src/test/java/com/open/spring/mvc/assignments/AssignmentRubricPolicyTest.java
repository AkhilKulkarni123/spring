package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiConnectionService;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiHouseModelClient;
import com.open.spring.mvc.aiconnections.AiProviderClient;
import com.open.spring.mvc.aiconnections.AiTestProvider;
import com.sun.net.httpserver.HttpServer;

class AssignmentRubricPolicyTest {
    private AssignmentRubricService service(HttpServer server, AiHouseModelClient house) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        var client = new AiProviderClient(new ObjectMapper(), base + "/gemini", "test-model", base + "/chat/completions");
        return new AssignmentRubricService(new AiGradingRouter(mock(AiConnectionService.class), client, house, "test-key", ""));
    }

    @Test
    void incompleteHouseRubricFallsBackToAValidatedSchoolRubric() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var mapper = new ObjectMapper();
        var request = new AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                request.set(mapper.readTree(exchange.getRequestBody()));
                byte[] body = mapper.writeValueAsBytes(Map.of("choices",
                        List.of(Map.of("message", Map.of("content", "Score 9 - Exemplar")))));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.createContext("/gemini", exchange -> {
            try (exchange) {
                byte[] body = mapper.writeValueAsBytes(Map.of("candidates",
                        List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", rubric(10))))))));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var house = AiTestProvider.house("http://127.0.0.1:" + server.getAddress().getPort());
            var service = service(server, house);

            assertEquals(AssignmentRubricService.SCORING_POLICY_VERSION + "\n\n" + rubric(10),
                    service.generateRubric("Loops", "", "Print 1 to 3.", 10.0));
            assertFalse(request.get().has("response_format"));
            assertTrue(request.get().at("/messages/0/content").asText().contains("Print 1 to 3."));
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 10, 100})
    void generatesSixScaledTiersWithSharedGradingPolicy(double points) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<String> sentPrompt = new AtomicReference<>();
        AtomicReference<String> reply = new AtomicReference<>(rubric(points));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gemini", exchange -> {
            var request = mapper.readTree(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sentPrompt.set(request.path("contents").get(0).path("parts").get(0).path("text").asText());
            byte[] body = mapper.writeValueAsBytes(Map.of("candidates",
                    List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", reply.get())))))));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var service = service(server, null);
            assertEquals(AssignmentRubricService.SCORING_POLICY_VERSION + "\n\n" + rubric(points), service.generateRubric("Loops", "Print a sequence", "Print 1 to 3.", points));
            String prompt = sentPrompt.get();
            assertTrue(prompt.contains("exactly six tiers"));
            assertTrue(prompt.contains(AssignmentRubricService.gradingPolicy(points)));
            // Numeric tier headings in the generation request must exactly match the scaled rubric.
            for (String heading : rubric(points).lines().filter(line -> line.startsWith("Score ")).toList()) {
                assertTrue(prompt.contains(heading), heading);
            }
            assertTrue(prompt.contains("ASSIGNMENT PAGE CONTENT:\nPrint 1 to 3."));

            reply.set("Score " + points * 0.9 + " — Strong / Exceptional\nScore 0 — Missing");
            assertNull(service.generateRubric("Loops", "Print a sequence", null, points));
        } finally {
            server.stop(0);
        }
    }

    private static String rubric(double points) {
        StringBuilder rubric = new StringBuilder();
        double[] fractions = {0.9,0.88,0.85,0.77,0.66,0.55};
        String[] labels = {"High Quality / Exemplar","Complete / Strong Understanding","Mostly Complete / Developing Understanding","Limited / Partial Understanding","Insufficient / Minimal Understanding","No Meaningful Attempt"};
        for (int i = 0; i < fractions.length; i++) {
            String score = java.math.BigDecimal.valueOf(Math.round(points * fractions[i] * 100) / 100.0)
                    .stripTrailingZeros().toPlainString();
            rubric.append("Score ").append(score).append(" — ").append(labels[i]).append("\nPrint the sequence.\n\n");
        }
        return rubric.toString().trim();
    }
}
