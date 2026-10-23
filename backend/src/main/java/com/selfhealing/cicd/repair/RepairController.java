package com.selfhealing.cicd.repair;

import java.util.Map;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.RepairPromptBuilder;
import com.selfhealing.cicd.parser.ParsedError;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.rca.RootCause;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;

@RestController
@RequestMapping("/api/repair")
public class RepairController {

    private final RepairPlanner repairPlanner;
    private final RepairPromptBuilder promptBuilder;
    private final LLMService llmService;

    public RepairController(RepairPlanner repairPlanner, RepairPromptBuilder promptBuilder, LLMService llmService) {
        this.repairPlanner = repairPlanner;
        this.promptBuilder = promptBuilder;
        this.llmService = llmService;
    }

    @GetMapping("/status")
    public LLMService.ConfigurationStatus status() {
        return llmService.configurationStatus();
    }

    @PostMapping("/plan")
    public RepairResponse plan(@RequestBody RepairRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Repair request is required.");
        }
        RepairPlan plan = repairPlanner.plan(request.rootCause(), request.parsedError());
        PatchProposal proposal;
        if (plan.repairStrategy() == RepairStrategy.NO_AUTOMATIC_REPAIR) {
            proposal = new PatchProposal(false, plan.repairStrategy(), "No automatic repair is available.",
                    null, null, "The deterministic classifier did not identify a safe repair strategy.");
        } else {
            proposal = llmService.propose(promptBuilder.build(plan));
        }
        return new RepairResponse(plan, proposal);
    }

    @ExceptionHandler({LLMService.LLMConfigurationException.class, IllegalArgumentException.class})
    ResponseEntity<Map<String, String>> invalidRepairRequest(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(LLMService.LLMServiceException.class)
    ResponseEntity<Map<String, String>> llmFailure(LLMService.LLMServiceException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", exception.getMessage()));
    }

    public record RepairRequest(ParsedError parsedError, RootCause rootCause) {
    }

    public record RepairResponse(RepairPlan repairPlan, PatchProposal patchProposal) {
    }
}
