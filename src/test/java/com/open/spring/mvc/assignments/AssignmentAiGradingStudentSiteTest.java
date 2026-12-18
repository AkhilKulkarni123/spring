package com.open.spring.mvc.assignments;

import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.assignment;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.student;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.AiTestProvider;
import com.open.spring.mvc.person.Person;

/**
 * A link submission to a page on a student's own site (name.github.io or name.opencodingsociety.com)
 * is AI-graded from the page's text. Other hosts, ports and user parts are never fetched.
 */
class AssignmentAiGradingStudentSiteTest {

    private static final String PAGE = """
            <html><head><title>Unit 2 Hacks</title><script>var secret = 1;</script></head>
            <body><header>Site menu</header><nav>Home | Blog</nav>
            <main><h1>Popcorn Hack 1</h1><p>I wrote a loop that sums an array.</p>
            <pre><code>for (int i = 0; i &lt; n; i++) {
                sum += a[i];
            }</code></pre><style>.x{}</style>
            <div class="code-runner-container"><div class="control-panel"><button>Run</button>
            <select><option>Pseudocode</option></select></div>
            <div class="output-container"><div class="output-content">Click Run to see output</div></div></div></main>
            <footer>Copyright</footer></body></html>
            """;

    private final AiTestProvider provider = new AiTestProvider();
    private final Person author = student(1L, "student");
    private AssignmentAiGradingService grader;
    private Assignment assignment;

    @BeforeEach
    void setUp() throws Exception {
        grader = spy(new AssignmentAiGradingService(new ObjectMapper(), mock(FileHandler.class), provider.router,
                "https://github-api.test", "", ""));
        assignment = assignment(1L, "hw-1");
        assignment.setHackWeights(AssignmentRubricService.hackWeightsJson(
                "Hack #1 (Weight: 60%) First task. Hack #2 (Weight: 40%) Second task."));
        provider.reply(SixBandGradingFixtures.twoHacks());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://jdoe.github.io/student/2025/09/01/unit2.html",
        "https://jdoe.github.io",
        "http://JDoe.GitHub.io/student/",
        "https://jdoe.opencodingsociety.com/blog/unit-2",
        "https://jdoe-2.opencodingsociety.com/?tab=hacks#part-1",
    })
    void acceptsPagesOnAStudentSite(String url) {
        assertTrue(AssignmentAiGradingService.isStudentSiteUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://github.io/student/",
        "https://a.b.github.io/",
        "https://jdoe.github.io.evil.com/",
        "https://evil.com/jdoe.github.io/",
        "https://jdoe.github.io@evil.com/",
        "https://user@jdoe.github.io/",
        "https://jdoe.github.io:8443/",
        "ftp://jdoe.github.io/",
        "https://opencodingsociety.com/",
        "https://example.com/work",
        "https://pages.opencodingsociety.com/python/variables",
        "https://Spring.opencodingsociety.com/api/jokes/",
        "https://open-coding-society.github.io/pages/python/variables",
        "not a url",
    })
    void refusesEverythingElse(String url) {
        assertFalse(AssignmentAiGradingService.isStudentSiteUrl(url));
    }

    @Test
    void fetchesOverHttpsWithoutTheFragment() {
        assertEquals(URI.create("https://jdoe.github.io/student/?a=1"),
                AssignmentAiGradingService.studentSiteUri("http://JDoe.github.io/student/?a=1#top"));
        assertNull(AssignmentAiGradingService.studentSiteUri("https://jdoe.github.io:80/"));
    }

    @Test
    void readsTheMainContentWithoutScriptsOrSiteChrome() {
        String text = AssignmentAiGradingService.pageText(PAGE, "https://jdoe.github.io/");

        assertTrue(text.startsWith("Title: Unit 2 Hacks"));
        assertTrue(text.contains("I wrote a loop that sums an array."));
        assertTrue(text.contains("for (int i = 0; i < n; i++) {\n    sum += a[i];\n}"), text);
        for (String left : new String[] {"secret", "Site menu", "Home | Blog", "Copyright", ".x{}", "Pseudocode", "Click Run"}) {
            assertFalse(text.contains(left), left);
        }
    }

    @Test
    void gradesTheTextOfALinkedStudentPage() throws Exception {
        doReturn(PAGE).when(grader).fetchStudentSiteHtml(URI.create("https://jdoe.opencodingsociety.com/unit2"));

        var result = grader.grade(linkSubmission("https://jdoe.opencodingsociety.com/unit2"));

        assertEquals("graded", result.status());
        assertTrue(provider.prompt().text().contains("I wrote a loop that sums an array."));
    }

    /** GitHub Pages answers 404 for /page/ when the page is page.html, so the slash is dropped and it is read again. */
    @Test
    void readsAPageLinkedWithAnExtraTrailingSlash() throws Exception {
        doReturn(null).when(grader).fetchStudentSiteHtml(URI.create("https://jdoe.github.io/portfolio/variables-hw/?v=2"));
        doReturn(PAGE).when(grader).fetchStudentSiteHtml(URI.create("https://jdoe.github.io/portfolio/variables-hw?v=2"));

        var result = grader.grade(linkSubmission("https://jdoe.github.io/portfolio/variables-hw/?v=2"));

        assertEquals("graded", result.status());
        assertTrue(provider.prompt().text().contains("I wrote a loop that sums an array."));
    }

    @Test
    void dropsOnlyTrailingSlashesOfAPath() {
        assertEquals(URI.create("https://jdoe.github.io/a/b"),
                AssignmentAiGradingService.withoutTrailingSlash(URI.create("https://jdoe.github.io/a/b//")));
        assertNull(AssignmentAiGradingService.withoutTrailingSlash(URI.create("https://jdoe.github.io/")));
        assertNull(AssignmentAiGradingService.withoutTrailingSlash(URI.create("https://jdoe.github.io/a/b")));
    }

    @Test
    void aPageThatCannotBeReadIsNotGradeable() throws Exception {
        doReturn(null).when(grader).fetchStudentSiteHtml(any());

        var result = grader.grade(linkSubmission("https://jdoe.github.io/missing"));

        assertEquals("not_gradeable", result.status());
        verify(provider.client, never()).generate(any(), any(), any());
    }

    @Test
    void aPageWithNoTextIsNotGradeable() throws Exception {
        doReturn("<html><body><script>game()</script></body></html>").when(grader).fetchStudentSiteHtml(any());

        assertEquals("not_gradeable", grader.grade(linkSubmission("https://jdoe.github.io/game")).status());
    }

    @Test
    void otherLinksAreStillNotFetched() throws Exception {
        var result = grader.grade(linkSubmission("https://example.com/work"));

        assertEquals("not_gradeable", result.status());
        verify(grader, never()).fetchStudentSiteHtml(any());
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
