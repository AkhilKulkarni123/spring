package com.open.spring.mvc.assignments;

import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.assignment;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.student;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.person.Person;

/**
 * A linked page with a Game Runner (the lessons' game.html include) is graded with the runner's code
 * and the level files its gameLevelClasses lists, read from the student's own site. A page that only
 * redirects is graded from the page it leads to, and games drawn by the page's own scripts are sent too.
 */
class AssignmentAiGradingGameRunnerTest {

    private static final String SITE = "https://jdoe.github.io";

    /** The shape the game.html include publishes: an import map, then the runner's code in a module script. */
    private static final String PAGE = """
            <html><head><title>My Games</title>
            <script type="importmap">{"imports": {"@assets/": "/portfolio/assets/"}}</script></head>
            <body><main><h1>My Games</h1><p>Four levels I built.</p>
            <div class="game-runner-container hide-editor" id="game-runner-my-games-0">
            <div class="output-container"><div class="control-panel">Game Status: Not Started</div></div></div>
            <script type="module">
            import { BaseRunner } from '/portfolio/assets/js/pages/runners/index.js';
              const defaultCode = `
            import GameControl from '@assets/js/GameEnginev1.1/essentials/GameControl.js';
            import GameLevelRpg from '@assets/js/projects/my-games/levels/GameLevelRpg.js';
            import GameLevelRace from '@assets/js/projects/my-games/levels/GameLevelRace.js';
            import { GameLevelJump as Jump } from './levels/GameLevelJump.js';
            import GameLevelElsewhere from 'https://evil.example/levels/GameLevelElsewhere.js';
            import GameLevelOther from 'https://other.github.io/levels/GameLevelOther.js';
            import GameLevelUp from '/../../etc/GameLevelUp.js';

            export const gameLevelClasses = [GameLevelRpg, GameLevelRpg, GameLevelRace, Jump, GameLevelElsewhere, GameLevelOther, GameLevelUp];
            export { GameControl };
            `.trim();
            </script></main></body></html>
            """;

    private final AiGradingRouter router = mock(AiGradingRouter.class);
    private final Person author = student(1L, "student");
    private AssignmentAiGradingService grader;
    private Assignment assignment;

    @BeforeEach
    void setUp() throws Exception {
        grader = spy(new AssignmentAiGradingService(new ObjectMapper(), mock(FileHandler.class), router,
                "https://github-api.test", "", ""));
        assignment = assignment(1L, "hw-1");
        when(router.generate(anyString(), any(), anyInt())).thenReturn(SixBandGradingFixtures.completeAssignment());
    }

    @Test
    void findsTheRunnersLevelFilesOnTheStudentsOwnSiteOnly() {
        var runners = AssignmentAiGradingService.gameRunners(PAGE, URI.create(SITE + "/portfolio/my-games/"));

        assertEquals(1, runners.size());
        assertTrue(runners.get(0).code().startsWith("import GameControl"));
        assertEquals(List.of(
                URI.create(SITE + "/portfolio/assets/js/projects/my-games/levels/GameLevelRpg.js"),
                URI.create(SITE + "/portfolio/assets/js/projects/my-games/levels/GameLevelRace.js"),
                URI.create(SITE + "/portfolio/my-games/levels/GameLevelJump.js")), runners.get(0).levelFiles());
    }

    @Test
    void gradesThePageWithItsRunnerCodeAndLevelFiles() throws Exception {
        URI page = URI.create(SITE + "/portfolio/my-games");
        doReturn(PAGE).when(grader).fetchStudentSiteHtml(page);
        doReturn("class GameLevelRpg { /* RPG_LEVEL_CODE */ }").when(grader)
                .fetchStudentSiteScript(URI.create(SITE + "/portfolio/assets/js/projects/my-games/levels/GameLevelRpg.js"));
        doReturn(null).when(grader)
                .fetchStudentSiteScript(URI.create(SITE + "/portfolio/assets/js/projects/my-games/levels/GameLevelRace.js"));
        doReturn("x".repeat(20000)).when(grader)
                .fetchStudentSiteScript(URI.create(SITE + "/portfolio/levels/GameLevelJump.js"));

        var result = grader.grade(linkSubmission(page.toString()));

        assertEquals("graded", result.status());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(router).generate(prompt.capture(), eq(author), eq(0));
        String sent = prompt.getValue();
        assertTrue(sent.contains("WEB PAGE WITH GAME CODE"));
        assertTrue(sent.contains("Four levels I built."));
        assertTrue(sent.contains("export const gameLevelClasses = [GameLevelRpg"));
        assertTrue(sent.contains("LEVEL FILE /portfolio/assets/js/projects/my-games/levels/GameLevelRpg.js:\nclass GameLevelRpg { /* RPG_LEVEL_CODE */ }"));
        assertTrue(sent.contains("LEVEL FILE /portfolio/assets/js/projects/my-games/levels/GameLevelRace.js:\n[This file could not be read"));
        assertTrue(sent.contains("x".repeat(8000) + "\n[Rest of this level file omitted.]"));
        assertFalse(sent.contains("x".repeat(8001)));
        assertFalse(sent.contains("BaseRunner"));
        verify(grader, times(3)).fetchStudentSiteScript(any());
    }

    @Test
    void aPageWithOnlyAGameRunnerIsStillGradeable() throws Exception {
        String bare = "<html><body><script type=\"module\">const defaultCode = `"
                + "import GameLevelA from '/levels/GameLevelA.js';\nexport const gameLevelClasses = [GameLevelA];`.trim();"
                + "</script></body></html>";
        doReturn(bare).when(grader).fetchStudentSiteHtml(any());
        doReturn("class GameLevelA {}").when(grader).fetchStudentSiteScript(URI.create(SITE + "/levels/GameLevelA.js"));

        assertEquals("graded", grader.grade(linkSubmission(SITE + "/game")).status());
        verify(router).generate(org.mockito.ArgumentMatchers.contains("class GameLevelA {}"), eq(author), eq(0));
    }

    @Test
    void aPageWithoutAGameRunnerIsReadAsBefore() throws Exception {
        doReturn("<html><body><main><p>Just text.</p><script>const defaultCode = 1;</script></main></body></html>")
                .when(grader).fetchStudentSiteHtml(any());

        assertEquals("graded", grader.grade(linkSubmission(SITE + "/page")).status());
        verify(router).generate(org.mockito.ArgumentMatchers.contains("Grade this WEB PAGE submission"), eq(author), eq(0));
        verify(grader, never()).fetchStudentSiteScript(any());
    }

    /** The lessons' root index.md: a post whose only content is a location.replace script. */
    private static final String ROOT_REDIRECT = """
            <html><head><title>Portfolio Home</title>
            <script>if (location.hostname === "localhost") { window.javaURI = "http://localhost:8585"; }</script></head>
            <body><main><h1>Portfolio Home</h1>
            <script>
              window.location.replace("/portfolio/my-games/");
            </script>
            <script type="module">import { exportToGist } from '/portfolio/assets/js/gist.js';</script>
            <p>Add to Calendar</p></main></body></html>
            """;

    @Test
    void findsOnlyARedirectOnTheSameStudentSite() {
        URI root = URI.create(SITE + "/portfolio");
        assertEquals(URI.create(SITE + "/portfolio/my-games/"), AssignmentAiGradingService.redirectTarget(ROOT_REDIRECT, root));
        for (String script : List.of("location.href = '/portfolio/games';", "window.location = \"/portfolio/games\"",
                "document.location.assign(`/portfolio/games`)")) {
            String html = "<html><body><main><script>" + script + "</script></main></body></html>";
            assertEquals(URI.create(SITE + "/portfolio/games"), AssignmentAiGradingService.redirectTarget(html, root), script);
        }
        assertEquals(URI.create(SITE + "/portfolio/games"), AssignmentAiGradingService.redirectTarget(
                "<html><head><meta http-equiv=\"Refresh\" content=\"0; url='/portfolio/games'\"></head><body></body></html>", root));
        for (String script : List.of("location.replace('https://evil.example/x');", "location.replace('https://other.github.io/x');",
                "if (done) location.replace('/portfolio/games');", "location.replace(`/portfolio/${page}`);",
                "location.replace('/portfolio/');")) {
            String html = "<html><body><main><script>" + script + "</script></main></body></html>";
            assertEquals(null, AssignmentAiGradingService.redirectTarget(html, root), script);
        }
    }

    @Test
    void gradesThePageARootRedirectLeadsTo() throws Exception {
        URI root = URI.create(SITE + "/portfolio");
        doReturn(ROOT_REDIRECT).when(grader).fetchStudentSiteHtml(root);
        doReturn(PAGE).when(grader).fetchStudentSiteHtml(URI.create(SITE + "/portfolio/my-games/"));
        doReturn("class GameLevelRpg {}").when(grader).fetchStudentSiteScript(any());

        assertEquals("graded", grader.grade(linkSubmission(root.toString())).status());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(router).generate(prompt.capture(), eq(author), eq(0));
        String sent = prompt.getValue();
        assertTrue(sent.contains("The submitted page /portfolio only redirects visitors to /portfolio/my-games/; what follows is that page."));
        assertTrue(sent.contains("Four levels I built."));
        assertTrue(sent.contains("LEVEL FILE /portfolio/assets/js/projects/my-games/levels/GameLevelRpg.js:\nclass GameLevelRpg {}"));
    }

    @Test
    void aRedirectWhoseTargetCannotBeReadIsStillGradedWithTheRedirect() throws Exception {
        doReturn(ROOT_REDIRECT).when(grader).fetchStudentSiteHtml(URI.create(SITE + "/portfolio"));
        doReturn(null).when(grader).fetchStudentSiteHtml(URI.create(SITE + "/portfolio/my-games/"));
        doReturn(null).when(grader).fetchStudentSiteHtml(URI.create(SITE + "/portfolio/my-games"));

        assertEquals("graded", grader.grade(linkSubmission(SITE + "/portfolio")).status());
        verify(router).generate(org.mockito.ArgumentMatchers.contains(
                "only redirects visitors to /portfolio/my-games/, which could not be read."), eq(author), eq(0));
    }

    @Test
    void sendsCanvasGamesWrittenIntoThePageButNotTheTemplatesScripts() throws Exception {
        String page = """
                <html><body><main><h1>Portfolio Home</h1><canvas id="r-game"></canvas>
                <script>/** Hiding the sidebar */ document.body.classList.add('x');</script>
                <script>
                  const rctx = document.getElementById("r-game").getContext("2d"); // JULY_4TH_RPG
                </script>
                <script type="module">import { exportToGist } from '/Portfolio/assets/js/gist.js';</script>
                <script type="application/json">{"getContext(": 1}</script></main></body></html>
                """;
        doReturn(page).when(grader).fetchStudentSiteHtml(any());

        assertEquals("graded", grader.grade(linkSubmission(SITE + "/Portfolio/")).status());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(router).generate(prompt.capture(), eq(author), eq(0));
        String sent = prompt.getValue();
        assertTrue(sent.contains("PAGE SCRIPT (drawn on the page's canvas):\nconst rctx = document.getElementById(\"r-game\").getContext(\"2d\"); // JULY_4TH_RPG"));
        assertFalse(sent.contains("Hiding the sidebar"));
        assertFalse(sent.contains("exportToGist"));
        assertFalse(sent.contains("{\"getContext(\": 1}"));
        verify(grader, never()).fetchStudentSiteScript(any());
    }

    private AssignmentSubmission linkSubmission(String url) {
        Map<String, Object> content = new HashMap<>();
        content.put("type", "link");
        content.put("url", url);
        AssignmentSubmission submission = new AssignmentSubmission();
        submission.setId(1L);
        submission.setAssignment(assignment);
        submission.setSubmitter(author);
        submission.setContent(content);
        return submission;
    }
}
