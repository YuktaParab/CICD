package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LLMServiceTest {

    private RestClient.Builder clientBuilder;

    @BeforeEach
    void setUp() {
        clientBuilder = RestClient.builder();
    }

    @Test
    void parsesSuccessfulStructuredProviderResponse() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"{\\\"success\\\":true,\\\"strategy\\\":\\\"FIX_TEST\\\",\\\"summary\\\":\\\"Fix test\\\",\\\"filePath\\\":\\\"src/Test.java\\\",\\\"replacementContent\\\":\\\"class Test {}\\\",\\\"explanation\\\":\\\"Corrected assertion\\\"}"}}]}
                        """, MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        var proposal = service.propose("repair prompt");

        assertTrue(proposal.success());
        assertEquals("src/Test.java", proposal.filePath());
        server.verify();
    }

    @Test
    void reportsModelNotFoundHttp404WithoutExposingProviderBody() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":\"model_not_found\",\"message\":\"model unavailable\"}}"));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "missing-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter request failed with HTTP status 404.", exception.getMessage());
        server.verify();
    }

    @Test
    void rejectsMalformedProviderResponse() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess("{\"choices\":[]}", MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter response did not contain proposal content.", exception.getMessage());
        server.verify();
    }

    @Test
    void reportsProviderFailureWithoutTreatingItAsARepair() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":\"temporarily_unavailable\",\"message\":\"try later\"}}"));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter provider is unavailable.", exception.getMessage());
        server.verify();
    }

    @Test
    void rejectsMissingApiKeyBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "", "test-model", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose("prompt"));
    }

    @Test
    void rejectsMissingModelBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "not-used", "", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose("prompt"));
    }

    @Test
    void rejectsMissingPromptBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "not-used", "test-model", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose(""));
    }

    @Test
    void readsFirstDotenvSettingWhenFileHasUtf8Bom() {
        assertEquals("value", LLMService.parseSettingLine("\uFEFFOPENROUTER_API_KEY=value",
                "OPENROUTER_API_KEY"));
    }

    @Test
    void sanitizesStructuredProviderDiagnosticsWithoutExposingSecretOrRawBody() {
        String secret = "secret-token";
        LLMService.ProviderError error = LLMService.providerError(
                "{\"error\":{\"code\":\"model_not_found\",\"message\":\"bad "
                        + secret + "\\nraw-details\"}}", secret);

        assertEquals("model_not_found", error.code());
        assertTrue(error.message().contains("[redacted]"));
        assertFalse(error.message().contains(secret));
        assertFalse(error.message().contains("\n"));
        assertFalse(error.message().contains("{\"error\""));
    }
}
