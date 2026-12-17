package com.selfhealing.cicd.orchestration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/self-healing")
public class SelfHealingController {

    private static final Pattern REPOSITORY_PATTERN =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*$");
    private static final Pattern COMMIT_SHA_PATTERN = Pattern.compile("^[a-fA-F0-9]{40}$");
    private static final int MAX_BUILD_LOG_LENGTH = 1_000_000;

    private final SelfHealingOrchestrationService orchestrationService;
    private final String workspaceRoot;

    public SelfHealingController(
            SelfHealingOrchestrationService orchestrationService,
            @Value("${self-healing.workspace-root:}") String workspaceRoot) {
        this.orchestrationService = orchestrationService;
        this.workspaceRoot = workspaceRoot;
    }

    @PostMapping("/run")
    public ResponseEntity<?> run(@RequestBody SelfHealingRequest request) {
        if (!validRequest(request)) {
            return badRequest("Invalid self-healing request.");
        }

        Path allowedDirectory = allowedDirectory(request.workingDirectory(), request.repository());
        if (allowedDirectory == null) {
            return badRequest("Working directory is not allowed.");
        }
        String sourceMismatch = checkoutMismatch(allowedDirectory, request.branch(), request.commitSha());
        if (sourceMismatch != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", sourceMismatch));
        }

        SelfHealingRequest safeRequest = new SelfHealingRequest(
                request.buildLog(), request.repository(), request.branch(), request.commitSha(), allowedDirectory);
        SelfHealingResult result;
        try {
            result = orchestrationService.heal(safeRequest);
        } catch (RuntimeException exception) {
            return unexpectedFailure(exception);
        }
        if (result.status() == SelfHealingResult.Status.INVALID_REQUEST) {
            return badRequest("Invalid self-healing request.");
        }
        if (result.status() == SelfHealingResult.Status.SUCCESS) {
            return ResponseEntity.ok(result);
        }
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(result);
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<Map<String, String>> unexpectedFailure(Exception exception) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Self-healing service is unavailable."));
    }

    private boolean validRequest(SelfHealingRequest request) {
        // A blank build log is allowed: the service then reproduces the failure from the checkout itself.
        return request != null
                && (request.buildLog() == null || request.buildLog().length() <= MAX_BUILD_LOG_LENGTH)
                && hasText(request.repository())
                && REPOSITORY_PATTERN.matcher(request.repository()).matches()
                && hasText(request.branch())
                && COMMIT_SHA_PATTERN.matcher(request.commitSha() == null ? "" : request.commitSha()).matches()
                && request.workingDirectory() != null;
    }

    private String checkoutMismatch(Path workingDirectory, String expectedBranch, String expectedCommit) {
        String branch = gitMetadata(workingDirectory, "rev-parse", "--abbrev-ref", "HEAD");
        String commit = gitMetadata(workingDirectory, "rev-parse", "HEAD");
        if (!expectedBranch.equals(branch) || !expectedCommit.equalsIgnoreCase(commit)) {
            return "Checkout/source mismatch: the checked-out branch or commit does not match the selected "
                    + "branch and commit. Check out the selected branch again before repair.";
        }
        if (!gitMetadata(workingDirectory, "status", "--porcelain",
                "--untracked-files=all", "--ignored=traditional").isBlank()) {
            return "Checkout/source mismatch: the checkout contains uncommitted changes. "
                    + "They were preserved; use a clean workspace before repair.";
        }
        return null;
    }

    private String gitMetadata(Path workingDirectory, String... arguments) {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(workingDirectory.toString());
        command.addAll(java.util.List.of(arguments));
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) {
                if (process != null) {
                    process.destroyForcibly();
                }
                return "";
            }
            return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (IOException exception) {
            return "";
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return "";
        }
    }

    private Path allowedDirectory(Path requestedDirectory, String repository) {
        if (!hasText(workspaceRoot) || requestedDirectory == null) {
            return null;
        }
        try {
            Path configuredRoot = Path.of(workspaceRoot).toRealPath();
            if (!Files.isDirectory(configuredRoot)) {
                return null;
            }
            Path canonicalDirectory = requestedDirectory.toRealPath();
            if (!Files.isDirectory(canonicalDirectory)
                    || !canonicalDirectory.startsWith(configuredRoot)) {
                return null;
            }
            String[] repositoryParts = repository.split("/", -1);
            if (repositoryParts.length != 2) {
                return null;
            }
            Path expectedDirectory = configuredRoot.resolve(repositoryParts[0])
                    .resolve(repositoryParts[1]).normalize().toRealPath();
            return canonicalDirectory.equals(expectedDirectory) ? canonicalDirectory : null;
        } catch (IOException | InvalidPathException exception) {
            return null;
        }
    }

    private ResponseEntity<Map<String, String>> badRequest(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
