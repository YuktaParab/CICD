package com.selfhealing.cicd.docker;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/docker")
public class DockerController {

    private final DockerExecutionService executionService;

    public DockerController(DockerExecutionService executionService) {
        this.executionService = executionService;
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
        return executionService.verify(Path.of(request.workingDirectory()),
                Duration.ofSeconds(timeoutSeconds));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", exception.getMessage()));
    }

    public record VerifyRequest(String workingDirectory, Long timeoutSeconds) {
    }
}
