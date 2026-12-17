package com.selfhealing.cicd.repair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.PatchParser;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

class RepairControllerTest {

    @Test
    void reportsConfigurationPresenceWithoutExposingValues() {
        LLMService service = new LLMService(RestClient.builder().build(),
                "secret-key", "configured-model", new PatchParser());
        RepairController controller = new RepairController(new RepairPlanner(),
                new com.selfhealing.cicd.ai.RepairPromptBuilder(), service);

        LLMService.ConfigurationStatus status = controller.status();

        assertTrue(status.apiKeyConfigured());
        assertTrue(status.modelConfigured());
        assertTrue(status.ready());
        assertEquals("configured-model", status.selectedModel());
        assertFalse(status.toString().contains("secret-key"));
    }

    @Test
    void reportsMissingConfigurationWithoutThrowing() {
        LLMService service = new LLMService(RestClient.builder().build(),
                "", "", new PatchParser());
        RepairController controller = new RepairController(new RepairPlanner(),
                new com.selfhealing.cicd.ai.RepairPromptBuilder(), service);

        ResponseEntity<?> response = controller.invalidRepairRequest(
                new LLMService.LLMConfigurationException("OpenRouter API key is not configured."));

        assertFalse(service.configurationStatus().ready());
        assertTrue(response.getBody().toString().contains("not configured"));
    }
}
