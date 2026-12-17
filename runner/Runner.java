import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

public class Runner {

    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("RUNNER_PORT", "8592"));
    private static final String HOST = System.getenv().getOrDefault("RUNNER_HOST", "0.0.0.0");
    private static final long TIMEOUT_MS = 3000;
    // Each program's output is kept up to this size; the rest is read and dropped.
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    // One stuck request must not hold up the others.
    private static final int WORKER_THREADS = 4;

    public static void main(String[] args) throws Exception {

        HttpServer server = HttpServer.create(
                new InetSocketAddress(HOST, PORT),
                0
        );

        server.createContext("/java", Runner::runJava);

        server.setExecutor(Executors.newFixedThreadPool(WORKER_THREADS));

        System.out.println("Java runner listening on port " + PORT);

        server.start();
    }

    private static void runJava(HttpExchange exchange) throws IOException {

        if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
            sendResponse(exchange, 405, "Method not allowed");
            return;
        }

        String requestBody = new String(
                exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8
        );

        String code = extractCode(requestBody);

        if (code == null || code.isBlank()) {
            sendResponse(exchange, 400, "{\"output\":\"No code provided.\"}");
            return;
        }

        Path tempDir = null;

        try {
            tempDir = Files.createTempDirectory("java-run-");

            String className = extractClassName(code);

            if (className == null) {
                sendResponse(
                        exchange,
                        400,
                        "{\"output\":\"No public class found in code.\"}"
                );
                return;
            }

            Path javaFile = tempDir.resolve(className + ".java");

            Files.writeString(javaFile, code);

            // Compile
			JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
			if (compiler == null) {
				throw new IllegalStateException(
					"Java compiler unavailable. Make sure you're running a JDK."
				);
			}
			int result = compiler.run(
					null,
					null,
					null,
					"-d",
					tempDir.toString(),
					javaFile.toString()
				);

			if (result != 0) {
				sendResponse(
					exchange,
					200,
					jsonOutput("Compilation error (exit code " + result + ").")
				);

				return;
			} 

			// Run
			Result ran = execute(
				new ProcessBuilder(
					"java",
					"-cp",
					tempDir.toString(),
					className
				).directory(tempDir.toFile())
			);

			if (!ran.finished()) {
				sendResponse(
					exchange,
					200,
					jsonOutput(
						"Execution timed out (" +
						(TIMEOUT_MS / 1000) +
						"s limit)."
					)
				);

				return;
			}

			sendResponse(
				exchange,
				200,
				jsonOutput(ran.output())
			);
        } catch (Exception e) {

            sendResponse(
                    exchange,
                    500,
                    jsonOutput(
                            "Error running code: " + e.getMessage()
                    )
            );

        } finally {

            if (tempDir != null) {
                cleanup(tempDir);
            }
        }
    }

    private record Result(boolean finished, int exitCode, String output) {
    }

    // Runs one process for at most TIMEOUT_MS and never waits on it past that:
    // - stdin is closed at once, so a program that reads input gets end-of-input
    //   instead of waiting forever;
    // - the output is read on its own thread, so the wait below can end while
    //   the program is still running or printing;
    // - on timeout the process and anything it started are killed.
    private static Result execute(ProcessBuilder builder)
            throws IOException, InterruptedException {

        Process process = builder.redirectErrorStream(true).start();

        process.getOutputStream().close();

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        AtomicBoolean truncated = new AtomicBoolean(false);

        Thread reader = new Thread(() -> {
            byte[] buffer = new byte[8192];

            try (InputStream in = process.getInputStream()) {
                int count;

                while ((count = in.read(buffer)) != -1) {
                    synchronized (captured) {
                        int room = MAX_OUTPUT_BYTES - captured.size();

                        if (count > room) {
                            truncated.set(true);
                        }

                        if (room > 0) {
                            captured.write(buffer, 0, Math.min(count, room));
                        }
                    }
                }
            } catch (IOException ignored) {
                // the process was killed while we were reading
            }
        });

        reader.setDaemon(true);
        reader.start();

        boolean finished = process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS);

        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(1, TimeUnit.SECONDS);
        }

        reader.join(1000);

        String output;

        synchronized (captured) {
            output = captured.toString(StandardCharsets.UTF_8);
        }

        if (truncated.get()) {
            output += "\n[Output cut off at " + (MAX_OUTPUT_BYTES / 1024) + " KB.]";
        }

        return new Result(finished, finished ? process.exitValue() : -1, output);
    }

    private static String extractClassName(String code) {

        Pattern pattern = Pattern.compile(
                "public\\s+class\\s+(\\w+)"
        );

        Matcher matcher = pattern.matcher(code);

        if (matcher.find()) {
            return matcher.group(1);
        }

        return null;
    }

    private static String extractCode(String json) {

        // Minimal JSON extraction for {"code":"..."}.
        // Replace with a proper JSON parser if desired.
        int start = json.indexOf("\"code\"");

        if (start == -1) {
            return null;
        }

        start = json.indexOf(':', start);

        if (start == -1) {
            return null;
        }

        start++;

        while (start < json.length() &&
                Character.isWhitespace(json.charAt(start))) {
            start++;
        }

        if (start >= json.length() || json.charAt(start) != '"') {
            return null;
        }

        start++;

        StringBuilder result = new StringBuilder();

        boolean escaped = false;

        for (int i = start; i < json.length(); i++) {

            char c = json.charAt(i);

            if (escaped) {
                switch (c) {
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case '"' -> result.append('"');
                    case '\\' -> result.append('\\');
                    default -> result.append(c);
                }

                escaped = false;

            } else if (c == '\\') {

                escaped = true;

            } else if (c == '"') {

                return result.toString();

            } else {

                result.append(c);
            }
        }

        return null;
    }

    private static String jsonOutput(String output) {

        String escaped = output
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");

        return "{\"output\":\"" + escaped + "\"}";
    }

    private static void sendResponse(
            HttpExchange exchange,
            int status,
            String body
    ) throws IOException {

        byte[] response =
                body.getBytes(StandardCharsets.UTF_8);

        exchange.getResponseHeaders()
                .set("Content-Type", "application/json");

        exchange.sendResponseHeaders(
                status,
                response.length
        );

        try (OutputStream output =
                     exchange.getResponseBody()) {

            output.write(response);
        }
    }

    private static void cleanup(Path dir) {

        try {

            Files.walk(dir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {

                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }

                    });

        } catch (IOException ignored) {
        }
    }
}
