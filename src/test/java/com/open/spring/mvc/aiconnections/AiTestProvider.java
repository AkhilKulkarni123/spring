package com.open.spring.mvc.aiconnections;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.person.Person;

/** A single offline provider behind the real router, so tests exercise per-attempt validation. */
public final class AiTestProvider {
    public final AiConnectionService connections = mock(AiConnectionService.class);
    public final AiProviderClient client = mock(AiProviderClient.class);
    public final AiGradingRouter router = new AiGradingRouter(connections, client, "test-key", "");

    public AiTestProvider() {
        when(client.isConfigured(AiProvider.gemini)).thenReturn(true);
    }

    public static AiConnectionService signedIn(long id) {
        var connections = mock(AiConnectionService.class);
        var person = mock(Person.class);
        when(person.getId()).thenReturn(id);
        when(connections.currentRequester()).thenReturn(person);
        return connections;
    }

    public static AiHouseModelClient house(String baseUrl) {
        var settings = mock(AiHouseSettingsRepository.class);
        when(settings.current()).thenReturn(new AiHouseSettingsRepository.HouseSettings(false, "22:00", "06:00",
                "UTC", AiHouseSettingsRepository.Preset.OCS_INTELLIGENCE, baseUrl, "qwen", "", 30, false, Map.of(), null, null));
        return new AiHouseModelClient(settings, new ObjectMapper());
    }

    public void reply(String answer) {
        doReturn(answer).when(client).generate(any(), any(), any());
    }

    public void fail(RuntimeException failure) {
        doThrow(failure).when(client).generate(any(), any(), any());
    }

    public AiPrompt prompt() {
        var prompt = ArgumentCaptor.forClass(AiPrompt.class);
        verify(client, atLeastOnce()).generate(any(), any(), prompt.capture());
        return prompt.getValue();
    }
}
