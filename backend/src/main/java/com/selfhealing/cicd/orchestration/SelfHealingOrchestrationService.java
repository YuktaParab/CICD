package com.selfhealing.cicd.orchestration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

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
import com.selfhealing.cicd.policy.PolicyDecision;
import com.selfhealing.cicd.policy.PolicyEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SelfHealingOrchestrationService {

    private static final String CONTAINER_WORKSPACE = "/workspace/";
    private static final int MAX_TARGET_FILE_BYTES = 200_000;
    static final Duration DEFAULT_MAX_DURATION = Duration.ofSeconds(300);
    private static final Logger LOGGER = LoggerFactory.getLogger(SelfHealingOrchestrationService.class);
    private static final Pattern ASSERTION = Pattern.compile(
            "\\bassert\\w*\\s*\\(|\\bassert\\s|\\bexpect\\s*\\(|\\.should\\b|\\bverify\\s*\\(");
    private static final Pattern JAVA_PUBLIC_TYPE = Pattern.compile(
            "\\bpublic\\s+(?:(?:abstract|final|sealed|non-sealed)\\s+)*(?:class|interface|enum|record)\\s+(\\w+)");

    private final LogParser logParser;
    private final RootCauseEngine rootCauseEngine;
    private final RepairPlanner repairPlanner;
    private final RepairPromptBuilder promptBuilder;
    private final LLMService llmService;
    private final DockerExecutionService dockerExecutionService;
    private final PatchApplier patchApplier;
    private final VerifiedRepairRegistry verifiedRepairRegistry;
    private final PolicyEngine policyEngine;
    private final int maxAttempts;
    private final Duration maxDuration;

    @Autowired
    public SelfHealingOrchestrationService(
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            VerifiedRepairRegistry verifiedRepairRegistry,
            PolicyEngine policyEngine,
            @Value("${self-healing.max-attempts:3}") int maxAttempts,
            @Value("${self-healing.max-duration-seconds:300}") long maxDurationSeconds) {
        // The registry must be the shared bean so GithubPublicationService can find verified repairs.
        this(new LogParser(), new RootCauseEngine(), repairPlanner, promptBuilder, llmService,
                dockerExecutionService, new PatchApplier(), verifiedRepairRegistry, maxAttempts,
                Duration.ofSeconds(maxDurationSeconds), policyEngine);
    }

    public SelfHealingOrchestrationService(
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            VerifiedRepairRegistry verifiedRepairRegistry,
            int maxAttempts) {
        this(repairPlanner, promptBuilder, llmService, dockerExecutionService, verifiedRepairRegistry, maxAttempts,
                DEFAULT_MAX_DURATION.toSeconds());
    }

    public SelfHealingOrchestrationService(
            RepairPlanner repairPlanner,
            RepairPromptBuilder promptBuilder,
            LLMService llmService,
            DockerExecutionService dockerExecutionService,
            VerifiedRepairRegistry verifiedRepairRegistry,
            int maxAttempts,
            long maxDurationSeconds) {
        this(repairPlanner, promptBuilder, llmService, dockerExecutionService, verifiedRepairRegistry,
                new PolicyEngine(), maxAttempts, maxDurationSeconds);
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
            int maxAttempts,
            Duration maxDuration) {
        this(logParser, rootCauseEngine, repairPlanner, promptBuilder, llmService, dockerExecutionService,
                patchApplier, verifiedRepairRegistry, maxAttempts, maxDuration, new PolicyEngine());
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
            int maxAttempts,
            Duration maxDuration,
            PolicyEngine policyEngine) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1.");
        }
        this.maxDuration = maxDuration;
        this.logParser = logParser;
        this.rootCauseEngine = rootCauseEngine;
        this.repairPlanner = repairPlanner;
        this.promptBuilder = promptBuilder;
        this.llmService = llmService;
        this.dockerExecutionService = dockerExecutionService;
        this.patchApplier = patchApplier;
        this.verifiedRepairRegistry = verifiedRepairRegistry;
        this.policyEngine = policyEngine;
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
                dockerExecutionService, patchApplier, new VerifiedRepairRegistry(), maxAttempts, DEFAULT_MAX_DURATION);
    }

    public SelfHealingResult heal(SelfHealingRequest request) {
        if (request == null || request.workingDirectory() == null
                || !Files.isDirectory(request.workingDirectory())) {
            return new SelfHealingResult(SelfHealingResult.Status.INVALID_REQUEST, null, null, null, List.of());
        }
        long started = System.nanoTime();
        LOGGER.info("Self-healing started for {} branch={} commit={} workspace={} (build log supplied: {}).",
                request.repository(), request.branch(), request.commitSha(), request.workingDirectory(),
                request.buildLog() != null && !request.buildLog().isBlank());
        SelfHealingResult result = heal(request, started + maxDuration.toNanos()).withCheckout(
                new SelfHealingResult.CheckoutMetadata(request.repository(), request.branch(),
                        request.commitSha(), request.workingDirectory()));
        LOGGER.info("Self-healing finished for {}: status={} attempts={} in {} s.", request.repository(),
                result.status(), result.attempts().size(), Duration.ofNanos(System.nanoTime() - started).toSeconds());
        return result;
    }

    private SelfHealingResult heal(SelfHealingRequest request, long deadline) {
        List<SelfHealingAttempt> attempts = new ArrayList<>();
        Set<String> attemptedPatches = new HashSet<>();
        PatchProposal previousProposal = null;
        String currentLog = request.buildLog();
        RootCause lastRootCause = null;
        RepairPlan lastRepairPlan = null;
        DockerExecutionResult lastVerification = null;
        boolean baselineReproduced = false;
        PolicyDecision lastPolicyDecision = null;
        try {
            if (currentLog == null || currentLog.isBlank()) {
                // No log supplied: reproduce the failure from the checkout itself so the log always matches it.
                DockerExecutionResult baseline = verifyCopy(request.workingDirectory(), null, null);
                if ("DEPENDENCY_UNAVAILABLE".equals(baseline.failureStage())) {
                    attempts.add(new SelfHealingAttempt(1, "UNVERIFIED", null, null, null, baseline,
                            baseline.failureReason()));
                    return result(SelfHealingResult.Status.UNVERIFIED, null, null, baseline, attempts);
                }
                if (!reproducesFailure(baseline)) {
                    attempts.add(new SelfHealingAttempt(1, "UNVERIFIED", null, null, null, baseline,
                            notReproducedReason(baseline)));
                    return result(SelfHealingResult.Status.UNVERIFIED, null, null, baseline, attempts);
                }
                currentLog = verificationLog(baseline);
                baselineReproduced = true;
            }
            for (int attemptNumber = 1; attemptNumber <= maxAttempts; attemptNumber++) {
                ParsedError parsedError = logParser.parse(currentLog);
                RootCause rootCause = rootCauseEngine.analyze(parsedError);
                RepairPlan repairPlan = repairPlanner.plan(rootCause, parsedError);
                PolicyDecision policyDecision = policyEngine.evaluate(repairPlan);
                lastPolicyDecision = policyDecision;
                lastRootCause = rootCause;
                lastRepairPlan = repairPlan;

                if (!policyDecision.allowed()) {
                    String status = policyDecision.status() == PolicyDecision.Status.MANUAL_REVIEW
                            ? "MANUAL_REVIEW" : "NON_REPAIRABLE";
                    attempts.add(new SelfHealingAttempt(attemptNumber, status, rootCause, repairPlan,
                            null, null, policyDecision.reason()));
                    SelfHealingResult.Status resultStatus = policyDecision.status() == PolicyDecision.Status.MANUAL_REVIEW
                            && repairPlan.repairStrategy() != RepairStrategy.NO_AUTOMATIC_REPAIR
                                    ? SelfHealingResult.Status.MANUAL_REVIEW
                                    : SelfHealingResult.Status.NON_REPAIRABLE;
                    return result(resultStatus, lastRootCause, lastRepairPlan,
                            lastVerification, attempts, lastPolicyDecision);
                }

                String targetPath = repairTarget(repairPlan, request.workingDirectory());
                if (targetPath == null) {
                    String missingTarget = repairPlan.relevantFilePath();
                    String failureReason = "The build log does not identify an existing file in this repository to repair. "
                            + "Paste compiler or test output that names the failing file and line "
                            + "(for example: code.java:18: error: ...), or leave the build log empty "
                            + "to detect the failure automatically.";
                    if (missingTarget != null && missingTarget.replace('\\', '/').endsWith("code.java")) {
                        failureReason = "Checkout/source mismatch: build output names code.java, but that file "
                                + "does not exist in the checked-out repository.";
                    }
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            null, lastVerification, failureReason));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }
                PatchApplier.FileSnapshot originalSnapshot;
                try {
                    originalSnapshot = patchApplier.snapshot(request.workingDirectory(), targetPath);
                    if (originalSnapshot.content().length > MAX_TARGET_FILE_BYTES) {
                        throw new PatchApplier.PatchApplicationException("The file to repair is too large.");
                    }
                } catch (PatchParser.PatchValidationException
                        | PatchApplier.PatchApplicationException exception) {
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            null, lastVerification, message(exception)));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                if (attemptNumber == 1 && !baselineReproduced) {
                    // A repair can only be proven if the unmodified repository fails the same verification.
                    DockerExecutionResult baseline = verifyCopy(request.workingDirectory(), null, null);
                    if (!reproducesFailure(baseline)) {
                        attempts.add(new SelfHealingAttempt(attemptNumber, "UNVERIFIED", rootCause, repairPlan,
                                null, baseline, notReproducedReason(baseline)));
                        return result(SelfHealingResult.Status.UNVERIFIED, rootCause, repairPlan,
                                baseline, attempts);
                    }
                }

                if (System.nanoTime() > deadline) {
                    // Bound the whole run so the dashboard always receives an answer.
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            null, lastVerification, "Stopped after the " + maxDuration.toSeconds()
                                    + "-second repair time limit; no verified repair was produced."));
                    LOGGER.info("Self-healing stopped at the time limit before attempt {}.", attemptNumber);
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                PatchProposal proposal;
                LOGGER.info("Attempt {}: requesting a {} patch for {}.", attemptNumber, repairPlan.repairStrategy(),
                        targetPath);
                try {
                    // Retries refine the previous whole-file proposal, because the new log describes that
                    // content. Verification still starts from a fresh copy of the original repository.
                    String currentContent = previousProposal != null && targetPath.equals(previousProposal.filePath())
                            ? previousProposal.replacementContent()
                            : new String(originalSnapshot.content(), StandardCharsets.UTF_8);
                    proposal = llmService.propose(promptBuilder.build(repairPlan, targetPath, currentContent,
                            currentLog));
                } catch (LLMService.InvalidProposalException exception) {
                    // Invalid or truncated output is not useful retry context; stop instead of resending it.
                    LOGGER.info("Attempt {}: unusable model response: {}", attemptNumber, message(exception));
                    attempts.add(new SelfHealingAttempt(attemptNumber, "INVALID_PROPOSAL", rootCause, repairPlan,
                            null, null, message(exception)));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                } catch (LLMService.LLMConfigurationException | LLMService.LLMServiceException exception) {
                    LOGGER.info("Attempt {}: repair service failed: {}", attemptNumber, message(exception));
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

                try {
                    validateProposal(proposal, repairPlan, targetPath, originalSnapshot);
                    // Each attempt is verified on a fresh copy holding only this patch, so the verified
                    // tree is exactly what applyIfUnchanged writes back below.
                    lastVerification = verifyCopy(request.workingDirectory(), proposal, originalSnapshot);
                    LOGGER.info("Attempt {}: verification exit={} stage={}.", attemptNumber,
                            lastVerification.exitCode(), lastVerification.failureStage());
                } catch (PatchParser.PatchValidationException
                        | PatchApplier.PatchApplicationException exception) {
                    LOGGER.info("Attempt {}: patch rejected: {}", attemptNumber, message(exception));
                    attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause, repairPlan,
                            proposal, null, message(exception)));
                    return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                            lastVerification, attempts);
                }

                if (lastVerification.success()) {
                    String publicationId = verifiedRepairRegistry.register(request.repository(),
                            request.workingDirectory(), proposal.filePath(), proposal.replacementContent());
                    if (publicationId == null) {
                        attempts.add(new SelfHealingAttempt(attemptNumber, "REPAIR_FAILED", rootCause,
                                repairPlan, proposal, lastVerification,
                                "Verified patch could not be registered for publication."));
                        return result(SelfHealingResult.Status.REPAIR_FAILED, rootCause, repairPlan,
                                lastVerification, attempts);
                    }
                    attempts.add(new SelfHealingAttempt(attemptNumber, "SUCCESS", rootCause, repairPlan,
                            proposal, lastVerification, null));
                    return new SelfHealingResult(SelfHealingResult.Status.SUCCESS, rootCause, repairPlan,
                            lastVerification, attempts, publicationId, policyDecision);
                }

                currentLog = verificationLog(lastVerification);
                previousProposal = proposal;
                attempts.add(new SelfHealingAttempt(attemptNumber,
                        attemptNumber == maxAttempts ? "RETRY_EXHAUSTED" : "VERIFICATION_FAILED",
                        rootCause, repairPlan, proposal, lastVerification,
                        lastVerification.failureReason()));
            }
            return result(SelfHealingResult.Status.RETRY_EXHAUSTED, lastRootCause, lastRepairPlan,
                    lastVerification, attempts, lastPolicyDecision);
        } catch (IOException exception) {
            attempts.add(new SelfHealingAttempt(attempts.size() + 1, "REPAIR_FAILED", lastRootCause,
                    lastRepairPlan, null, lastVerification, "Could not create isolated working copy."));
            return result(SelfHealingResult.Status.REPAIR_FAILED, lastRootCause, lastRepairPlan,
                    lastVerification, attempts);
        }
    }

    private DockerExecutionResult verifyCopy(Path workingDirectory, PatchProposal proposal,
            PatchApplier.FileSnapshot originalSnapshot) throws IOException {
        Path isolatedDirectory = copyToIsolatedDirectory(workingDirectory);
        try {
            if (proposal != null) {
                // Also rejects no-op patches and copies that differ from the original snapshot.
                patchApplier.applyIfUnchanged(proposal, isolatedDirectory, originalSnapshot);
            }
            return dockerExecutionService.verify(isolatedDirectory);
        } finally {
            deleteIsolatedDirectory(isolatedDirectory);
        }
    }

    private String notReproducedReason(DockerExecutionResult baseline) {
        if (baseline.success()) {
            return "The unmodified repository already passes verification; the reported failure was not reproduced.";
        }
        if ("DEPENDENCY_UNAVAILABLE".equals(baseline.failureStage())) {
            return baseline.failureReason();
        }
        return "The original failure could not be reproduced: " + baseline.failureReason();
    }

    private boolean reproducesFailure(DockerExecutionResult baseline) {
        return baseline != null && !baseline.success()
                && ("BUILD".equals(baseline.failureStage()) || "TEST".equals(baseline.failureStage()));
    }

    private String repairTarget(RepairPlan repairPlan, Path workingDirectory) {
        String candidate = repairPlan.relevantFilePath();
        if (candidate == null || candidate.isBlank()) {
            if (repairPlan.repairStrategy() == RepairStrategy.ADD_DEPENDENCY
                    || repairPlan.repairStrategy() == RepairStrategy.FIX_BUILD_COMMAND) {
                for (String manifest : List.of("package.json", "pom.xml")) {
                    if (existingFile(workingDirectory, manifest)) {
                        return manifest;
                    }
                }
            }
            return null;
        }
        boolean mavenProject = Files.isRegularFile(workingDirectory.resolve("pom.xml"));
        if (repairPlan.repairStrategy() == RepairStrategy.ADD_DEPENDENCY && mavenProject) {
            return "pom.xml";
        }
        String normalized = candidate.strip().replace('\\', '/');
        if (normalized.startsWith(CONTAINER_WORKSPACE)) {
            normalized = normalized.substring(CONTAINER_WORKSPACE.length());
        } else if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:/.*")) {
            try {
                Path root = workingDirectory.toRealPath();
                Path absolute = Path.of(candidate.strip()).normalize();
                if (!absolute.startsWith(root)) {
                    return null;
                }
                normalized = root.relativize(absolute).toString().replace('\\', '/');
            } catch (IOException | InvalidPathException exception) {
                return null;
            }
        }
        if (existingFile(workingDirectory, normalized)) {
            return normalized;
        }
        if (mavenProject) {
            return null;
        }
        return normalized.contains("/") ? null : uniqueFileNamed(workingDirectory, normalized);
    }

    private String uniqueFileNamed(Path workingDirectory, String fileName) {
        try (Stream<Path> paths = Files.walk(workingDirectory)) {
            List<String> matches = paths
                    .filter(path -> fileName.equals(path.getFileName().toString()))
                    .map(path -> workingDirectory.relativize(path).toString().replace('\\', '/'))
                    .filter(path -> !path.matches("(^|.*/)(\\.git|node_modules|target)/.*"))
                    .limit(2)
                    .toList();
            return matches.size() == 1 && existingFile(workingDirectory, matches.get(0)) ? matches.get(0) : null;
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    private boolean existingFile(Path workingDirectory, String relativePath) {
        try {
            return patchApplier.snapshot(workingDirectory, relativePath).exists();
        } catch (PatchParser.PatchValidationException | PatchApplier.PatchApplicationException exception) {
            return false;
        }
    }

    private SelfHealingResult result(SelfHealingResult.Status status, RootCause rootCause,
            RepairPlan repairPlan, DockerExecutionResult verification, List<SelfHealingAttempt> attempts) {
        return result(status, rootCause, repairPlan, verification, attempts, null);
    }

    private SelfHealingResult result(SelfHealingResult.Status status, RootCause rootCause,
            RepairPlan repairPlan, DockerExecutionResult verification, List<SelfHealingAttempt> attempts,
            PolicyDecision policyDecision) {
        return new SelfHealingResult(status, rootCause, repairPlan, verification, attempts, null, policyDecision);
    }

    private Path copyToIsolatedDirectory(Path source) throws IOException {
        Path isolated = Files.createTempDirectory("self-healing-");
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                if (Files.isSymbolicLink(path)) {
                    throw new IOException("Symbolic links are not allowed in verification workspaces.");
                }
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

    private void validateProposal(PatchProposal proposal, RepairPlan repairPlan, String targetPath,
            PatchApplier.FileSnapshot originalSnapshot) {
        PatchParser.validateFilePath(proposal.filePath());
        if (proposal.strategy() != repairPlan.repairStrategy()) {
            throw new PatchParser.PatchValidationException("Patch strategy does not match the repair plan.");
        }
        if (!targetPath.equals(proposal.filePath().replace('\\', '/'))) {
            throw new PatchParser.PatchValidationException(
                    "Patch must modify the file identified by the build log: " + targetPath);
        }
        if (targetPath.toLowerCase().endsWith(".java")) {
            validateJavaSyntax(proposal.replacementContent(), targetPath);
        }
        if (repairPlan.repairStrategy() == RepairStrategy.FIX_TEST
                && changesAssertions(new String(originalSnapshot.content(), StandardCharsets.UTF_8),
                        proposal.replacementContent())) {
            // A test made to pass by editing its expectations proves nothing about the code under test.
            throw new PatchParser.PatchValidationException(
                    "Test repairs must not remove or change existing assertions; the code under test must be fixed.");
        }
    }

    private void validateJavaSyntax(String replacement, String targetPath) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new PatchParser.PatchValidationException(
                    "Java syntax validation is unavailable because no JDK compiler is installed.");
        }
        Path temporaryDirectory = null;
        try {
            temporaryDirectory = Files.createTempDirectory("self-healing-java-syntax-");
            java.util.regex.Matcher publicType = JAVA_PUBLIC_TYPE.matcher(replacement);
            String publicName = publicType.find() ? publicType.group(1) : null;
            String sourceName = publicName == null ? "ProposedCode.java" : publicName + ".java";
            if (publicName != null) {
                String fileName = Path.of(targetPath).getFileName().toString();
                if (fileName.endsWith(".java")) {
                    String expectedName = fileName.substring(0, fileName.length() - 5);
                    if (!expectedName.equals(publicName)) {
                        throw new PatchParser.PatchValidationException(
                                "Public Java type " + publicName + " must match filename " + expectedName + ".java.");
                    }
                }
            }
            Path source = temporaryDirectory.resolve(sourceName);
            Files.writeString(source, replacement, StandardCharsets.UTF_8);
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
                    diagnostics, null, StandardCharsets.UTF_8)) {
                Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjects(source);
                compiler.getTask(null, fileManager, diagnostics,
                        List.of("-proc:none", "-Xlint:none"),
                        null, units).call();
            }
            for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() != Diagnostic.Kind.ERROR) {
                    continue;
                }
                String message = diagnostic.getMessage(null).toLowerCase(Locale.ROOT);
                if (isJavaSyntaxDiagnostic(message)) {
                    throw new PatchParser.PatchValidationException(
                            "Generated Java code is syntactically invalid: " + diagnostic.getMessage(null));
                }
            }
        } catch (PatchParser.PatchValidationException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new PatchParser.PatchValidationException("Generated Java syntax could not be checked.", exception);
        } finally {
            deleteTemporaryDirectory(temporaryDirectory);
        }
    }

    private boolean isJavaSyntaxDiagnostic(String message) {
        return message.contains("';' expected")
                || message.contains("expected")
                && (message.contains("';'") || message.contains("'}'") || message.contains("')'"))
                || message.contains("illegal start")
                || message.contains("not a statement")
                || message.contains("reached end of file")
                || message.contains("array creation with both dimension expression")
                || message.contains("illegal line end")
                || message.contains("class, interface, enum, or record expected");
    }

    private void deleteTemporaryDirectory(Path temporaryDirectory) {
        if (temporaryDirectory == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(temporaryDirectory)) {
            paths.sorted((left, right) -> right.compareTo(left))
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    private boolean changesAssertions(String original, String replacement) {
        Map<String, Integer> remaining = new HashMap<>();
        for (String line : replacement.split("\\R")) {
            remaining.merge(line.strip(), 1, Integer::sum);
        }
        for (String line : original.split("\\R")) {
            String stripped = line.strip();
            if (remaining.merge(stripped, -1, Integer::sum) < 0 && ASSERTION.matcher(stripped).find()) {
                return true;
            }
        }
        return false;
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
