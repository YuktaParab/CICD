package com.selfhealing.cicd.docker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

public record DockerConfig(
        Path workingDirectory,
        String image,
        Duration timeout,
        String dependencyCommand,
        String buildCommand,
        String testCommand,
        long memoryMb,
        int cpus) {

    public DockerConfig(Path workingDirectory, String image, Duration timeout,
            String buildCommand, String testCommand, long memoryMb, int cpus) {
        this(workingDirectory, image, timeout, "npm install --ignore-scripts",
                buildCommand, testCommand, memoryMb, cpus);
    }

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
        if (buildCommand == null || buildCommand.isBlank()
                || testCommand == null || testCommand.isBlank()) {
            throw new IllegalArgumentException("Deterministic verification commands are required.");
        }
        if (memoryMb <= 0 || cpus <= 0) {
            throw new IllegalArgumentException("Docker resource limits must be positive.");
        }
    }

    public static DockerConfig defaults(Path workingDirectory) {
        return new DockerConfig(workingDirectory, "node:22-alpine", Duration.ofMinutes(5),
                "npm run build", "npm test", 1024, 1);
    }

    public static DockerConfig mavenDefaults(Path workingDirectory) {
        return new DockerConfig(workingDirectory, "maven:3.9-eclipse-temurin-21",
                Duration.ofMinutes(5), "", "mvn -B -DskipTests package", "mvn -B test", 2048, 2);
    }
}
