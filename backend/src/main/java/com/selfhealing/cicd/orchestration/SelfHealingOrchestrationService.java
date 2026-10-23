package com.selfhealing.cicd.orchestration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.PatchParser;
import com.selfhealing.cicd.ai.RepairPromptBuilder;
import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.docker.DockerExecutionService;
import com.selfhealing.cicd.parser.LogParser;
import com.selfhealing.cicd.parser.ParsedError;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.rca.RootCause;
import com.selfhealing.cicd.rca.RootCauseEngine;
import com.selfhealing.cicd.repair.PatchApplier;
import com.selfhealing.cicd.repair.PatchProposal;
import com.selfhealing.cicd.repair.RepairPlan;
import com.selfhealing.cicd.repair.RepairPlanner;
import com.selfhealing.cicd.github.service.VerifiedRepairRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SelfHealingOrchestrationService {

    private final LogParser logParser;
    private final RootCauseEngine rootCauseEngine;
    private final RepairPlanner repairPlanner;
    private final RepairPromptBuilder promptBuilder;
    private final LLMService llmService;
    private final DockerExecutionService dockerExecutionService;
    private final PatchApplier patchApplier;
    private final VerifiedRepairRegistry verifiedRepairRegistry;
    private final int maxAttempts;

    @Autowired
    public SelfHealingOrchestrationService(
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            @Value("${self-healing.max-attempts:3}") int maxAttempts) {
        this(new LogParser(), new RootCauseEngine(), repairPlanner, promptBuilder, llmService,
                dockerExecutionService, new PatchApplier(), new VerifiedRepairRegistry(), maxAttempts);
    }

    SelfHealingOrchestrationService(
            LogParser logParser,
            RootCauseEngine rootCauseEngine,
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            PatchApplier patchApplier,
            VerifiedRepairRegistry verifiedRepairRegistry,
            int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1.");
        }
        this.logParser = logParser;
        this.rootCauseEngine = rootCauseEngine;
        this.repairPlanner = repairPlanner;
        this.promptBuilder = promptBuilder;
        this.llmService = llmService;
        this.dockerExecutionService = dockerExecutionService;
        this.patchApplier = patchApplier;
        this.verifiedRepairRegistry = verifiedRepairRegistry;
        this.maxAttempts = maxAttempts;
    }

    SelfHealingOrchestrationService(
            LogParser logParser,
            RootCauseEngine rootCauseEngine,
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            PatchApplier patchApplier,
            int maxAttempts) {
        this(logParser, rootCauseEngine, repairPlanner, promptBuilder, llmService,
                dockerExecutionService, patchApplier, new VerifiedRepairRegistry(), maxAttempts);
    }

    public SelfHealingResult heal(SelfHealingRequest request) {
        if (request == null || request.workingDirectory() == null
                || !Files.isDirectory(request.workingDirectory())) {
            return new SelfHealingResult(SelfHealingResult.Status.INVALID_REQUEST, null, null, null, List.of());
        }

        List<SelfHealingAttempt> attempts = new ArrayList<>();
        Set<String> attemptedPatches = new HashSet<>();
        Path isolatedDirectory = null;
        String currentLog = request.buildLog();
        RootCause lastRootCause = null;
        RepairPlan lastRepairPlan = null;
        DockerExecutionResult lastVerification = null;
        try {
            isolatedDirectory = copyToIsolatedDirectory(request.workingDirectory());
            for (int attemptNumber = 1; attemptNumber <= maxAttempts; attemptNumber++) {
                ParsedError parsedError = logParser.parse(currentLog);
                RootCause rootCause = rootCauseEngine.analyze(parsedError);
                RepairPlan repairPlan = repairPlanner.plan(rootCause, parsedError);
                lastRootCause = rootCause;
                lastRepairPlan = repairPlan;

                if (repairPlan.repairStrategy() == RepairStrategy.NO_AUTOMATIC_REPAIR) {
                    attempts.add(new SelfHealingAttempt(attemptNumber, "NON_REPAIRABLE", rootCause, repairPlan,
                            null, null, "The failure does not have a safe automatic repair strategy."));
                    return result(SelfHealingResult.Status.NON_REPAIRABLE, lastRootCause, lastRepairPlan,
                            lastVerification, attempts);
                }

                PatchProposal proposal;
                try {
                    proposal = llmService.propose(promptBuilder.build(repairPlan));
                } catch (LLMService.LLMConfigurationException | LLMService.LLMServiceException exception) {
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            null, null, message(exception)));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                if (proposal == null || !proposal.success()) {
                    String reason = proposal == null ? "The repair service returned no patch proposal."
                            : "The repair service did not produce a successful patch proposal.";
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            proposal, null, reason));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }
                String patchKey = proposal.filePath() + "\n" + proposal.replacementContent();
                if (!attemptedPatches.add(patchKey)) {
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            proposal, null, "The same failed patch was proposed again."));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                PatchApplier.FileSnapshot originalSnapshot;
                try {
                    originalSnapshot = patchApplier.snapshot(request.workingDirectory(), proposal.filePath());
                    validateProposal(proposal, repairPlan);
                    patchApplier.apply(proposal, isolatedDirectory);
                } catch (PatchParser.PatchValidationException
                        | PatchApplier.PatchApplicationException exception) {
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            proposal, null, message(exception)));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                lastVerification = dockerExecutionService.verify(isolatedDirectory);
                if (lastVerification.success()) {
                    try {
                        patchApplier.applyIfUnchanged(proposal, request.workingDirectory(), originalSnapshot);
                    } catch (PatchApplier.PatchApplicationException exception) {
                        attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause,
                                repairPlan, proposal, lastVerification, message(exception)));
                        return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                                lastVerification, attempts);
                    }
                    String publicationId = verifiedRepairRegistry.register(request.repository(),
                            request.workingDirectory(), proposal.filePath(), proposal.replacementContent());
                    if (publicationId == null) {
                        attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause,
                                repairPlan, proposal, lastVerification,
                                "Verified patch was written but could not be registered for publication."));
                        return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                                lastVerification, attempts);
                    }
                    attempts.add(new SelfHealingAttempt(attemptNumber, "SUCCESS", rootCause, repairPlan,
                            proposal, lastVerification, null));
                    return new SelfHealingResult(SelfHealingResult.Status.SUCCESS, rootCause, repairPlan,
                            lastVerification, attempts, publicationId);
                }

                currentLog = verificationLog(lastVerification);
                attempts.add(new SelfHealingAttempt(attemptNumber,
                        attemptNumber == maxAttempts ? "RETRY_EXHAUSTED" : "VERIFICATION_FAILED",
                        rootCause, repairPlan, proposal, lastVerification,
                        lastVerification.failureReason()));
            }
            return result(SelfHealingResult.Status.RETRY_EXHAUSTED, lastRootCause, lastRepairPlan,
                    lastVerification, attempts);
        } catch (IOException exception) {
            attempts.add(new SelfHealingAttempt(attempts.size() + 1, "REPAIR_FAILED", lastRootCause,
                    lastRepairPlan, null, lastVerification, "Could not create isolated working copy."));
            return result(SelfHealingResult.Status.REPAIR_FAILED, lastRootCause, lastRepairPlan,
                    lastVerification, attempts);
        } finally {
            deleteIsolatedDirectory(isolatedDirectory);
        }
    }

    private SelfHealingResult result(SelfHealingResult.Status status, RootCause rootCause,
            RepairPlan repairPlan, DockerExecutionResult verification, List<SelfHealingAttempt> attempts) {
        return new SelfHealingResult(status, rootCause, repairPlan, verification, attempts);
    }

    private Path copyToIsolatedDirectory(Path source) throws IOException {
        Path isolated = Files.createTempDirectory("self-healing-");
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path relative = source.relativize(path);
                Path target = isolated.resolve(relative);
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(path, target);
                }
            }
        }
        return isolated;
    }

    private String verificationLog(DockerExecutionResult verification) {
        return (verification.stdout() == null ? "" : verification.stdout()) + "\n"
                + (verification.stderr() == null ? "" : verification.stderr());
    }

    private void validateProposal(PatchProposal proposal, RepairPlan repairPlan) {
        PatchParser.validateFilePath(proposal.filePath());
        if (proposal.strategy() != repairPlan.repairStrategy()) {
            throw new PatchParser.PatchValidationException("Patch strategy does not match the repair plan.");
        }
    }

    private String message(RuntimeException exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private void deleteIsolatedDirectory(Path isolatedDirectory) {
        if (isolatedDirectory == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(isolatedDirectory)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Temporary verification files are not part of the repository.
                }
            });
        } catch (IOException ignored) {
            // The verification result is already available to the caller.
        }
    }
}
