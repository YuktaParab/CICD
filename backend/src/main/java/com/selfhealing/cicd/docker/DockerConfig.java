package com.selfhealing.cicd.docker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

public record DockerConfig(
        Path workingDirectory,
        String image,
        Duration timeout,
        String buildCommand,
        String testCommand,
        long memoryMb,
        int cpus) {

    public DockerConfig {
        if (workingDirectory == null || !Files.isDirectory(workingDirectory)) {
            throw new IllegalArgumentException("An existing isolated working directory is required.");
        }
        if (image == null || image.isBlank() || image.contains(" ")) {
            throw new IllegalArgumentException("A valid Docker image is required.");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Docker timeout must be positive.");
        }
        if (!"npm run build".equals(buildCommand) || !"npm test".equals(testCommand)) {
            throw new IllegalArgumentException("Only deterministic Node verification commands are supported.");
        }
        if (memoryMb <= 0 || cpus <= 0) {
            throw new IllegalArgumentException("Docker resource limits must be positive.");
        }
    }

    public static DockerConfig defaults(Path workingDirectory) {
        return new DockerConfig(workingDirectory, "node:22-alpine", Duration.ofMinutes(5),
                "npm run build", "npm test", 1024, 1);
    }
}
