package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.http.*;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.AiTestProvider;

class AssignmentGistRevisionTest {
    private static final String ID = "abc123def456";
    private static final String REVISION = "a".repeat(40);

    @ParameterizedTest @ValueSource(booleans={false,true})
    @SuppressWarnings("unchecked")
    void explicitRevisionReadsThatVersionAndNeverFallsBackToLatest(boolean missing) throws Exception {
        var http = mock(HttpClient.class);
        HttpResponse<String> reply = mock(HttpResponse.class);
        when(reply.statusCode()).thenReturn(missing ? 404 : 200);
        when(reply.body()).thenReturn("{\"files\":{\"answer.java\":{\"content\":\"Submitted revision\"}}}");
        when(http.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(reply);
        var provider = new AiTestProvider();
        provider.reply(SixBandGradingFixtures.completeAssignment());
        var grader = new AssignmentAiGradingService(new ObjectMapper(),mock(FileHandler.class),provider.router,"https://api.test","","");
        ReflectionTestUtils.setField(grader,"httpClient",http);
        var work = new AssignmentSubmission(); work.setAssignment(new Assignment());
        work.setContent(Map.of("type","code","url","https://gist.github.com/student/"+ID+"/"+REVISION));
        assertEquals(missing ? "not_gradeable" : "graded",grader.grade(work).status());
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http,times(1)).send(request.capture(),any());
        assertEquals("/gists/"+ID+"/"+REVISION,request.getValue().uri().getPath());
        if(missing) verifyNoInteractions(provider.client);
        else assertTrue(provider.prompt().text().contains("Submitted revision"));
    }
}
