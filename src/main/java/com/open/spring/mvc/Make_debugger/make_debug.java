package com.open.spring.mvc.Make_debugger;

import org.springframework.stereotype.Service;

import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class make_debug {

    private final AiGradingRouter router;

    public String analyzeLog(String log) {
        String instruction = """
                You are an AI assistant that analyzes Jekyll build logs.

                Your job:
                1. Determine whether the build succeeded or failed.
                2. If it failed, identify the most likely cause.
                3. Recommend what a student should do to fix the build or Makefile.
                4. Do not print the full log contents.
                5. Keep the answer concise and actionable.
                """;
        String tail = log.substring(Math.max(0, log.length() - 8000));
        return router.generateForCurrentUser(AiPrompt.text(instruction + "\n\n" + tail)).trim();
    }
}
