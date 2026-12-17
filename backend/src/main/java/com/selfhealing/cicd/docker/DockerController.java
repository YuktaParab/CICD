package com.selfhealing.cicd.docker;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Value;

@RestController
@RequestMapping("/api/docker")
public class DockerController {

    private final DockerExecutionService executionService;
    private final String workspaceRoot;

    public DockerController(DockerExecutionService executionService,
            @Value("${self-healing.workspace-root:}") String workspaceRoot) {
        this.executionService = executionService;
        this.workspaceRoot = workspaceRoot;
    }

    @PostMapping("/verify")
    public DockerExecutionResult verify(@RequestBody VerifyRequest request) {
        if (request == null || request.workingDirectory() == null || request.workingDirectory().isBlank()) {
            throw new IllegalArgumentException("workingDirectory is required.");
        }
        long timeoutSeconds = request.timeoutSeconds() == null ? 300 : request.timeoutSeconds();
        if (timeoutSeconds < 1 || timeoutSeconds > 1800) {
            throw new IllegalArgumentException("timeoutSeconds must be between 1 and 1800.");
        }
        Path approvedDirectory = approvedDirectory(Path.of(request.workingDirectory()));
        if (approvedDirectory == null) {
            throw new IllegalArgumentException("workingDirectory is outside the approved workspace.");
        }
        return executionService.verify(approvedDirectory,
                Duration.ofSeconds(timeoutSeconds));
    }

    private Path approvedDirectory(Path requestedDirectory) {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return null;
        }
        try {
            Path root = Path.of(workspaceRoot).toRealPath();
            Path directory = requestedDirectory.toRealPath();
            return Files.isDirectory(directory) && directory.startsWith(root) ? directory : null;
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", exception.getMessage()));
    }

    public record VerifyRequest(String workingDirectory, Long timeoutSeconds) {
    }
}
