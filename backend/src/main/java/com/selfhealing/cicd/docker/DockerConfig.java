package com.selfhealing.cicd.docker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

public record DockerConfig(
        Path workingDirectory,
        String image,
        Duration timeout,
        String dependencyCommand,
        String buildCommand,
        String testCommand,
        long memoryMb,
        int cpus) {

    public static final String JAVA_IMAGE = "maven:3.9-eclipse-temurin-21";
    public static final String GRADLE_IMAGE = "gradle:8-jdk21";
    public static final String JAVAC_OUTPUT_DIRECTORY = "/tmp/javac-classes";
    public static final Pattern SAFE_JAVA_SOURCE = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_./-]*\\.java$");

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

    /**
     * Compiles standalone Java sources with javac only. Classes go to a bounded tmpfs outside the
     * workspace, annotation processors are disabled and nothing compiled is executed. The test
     * command is never run for this configuration; it repeats the compile command only because
     * both commands are required.
     */
    public static DockerConfig javacDefaults(Path workingDirectory, Duration timeout, List<String> sources) {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("At least one Java source file is required.");
        }
        StringBuilder command = new StringBuilder("javac -J-Xmx512m -proc:none -implicit:none -nowarn")
                .append(" -encoding UTF-8 -d ").append(JAVAC_OUTPUT_DIRECTORY);
        for (String source : sources) {
            if (!SAFE_JAVA_SOURCE.matcher(source).matches() || source.contains("..")) {
                throw new IllegalArgumentException("Unsupported Java source path: " + source);
            }
            command.append(" '").append(source).append('\'');
        }
        return new DockerConfig(workingDirectory, JAVA_IMAGE, timeout, "",
                command.toString(), command.toString(), 1024, 1);
    }

    public static DockerConfig mavenDefaults(Path workingDirectory) {
        return new DockerConfig(workingDirectory, "maven:3.9-eclipse-temurin-21",
                Duration.ofMinutes(5), "", "mvn -o -B -DskipTests package", "mvn -o -B test", 2048, 2);
    }

    public static DockerConfig gradleDefaults(Path workingDirectory, Duration timeout) {
        boolean wrapper = Files.isRegularFile(workingDirectory.resolve("gradlew"));
        String buildTool = wrapper ? "./gradlew --no-daemon" : "gradle --no-daemon";
        return new DockerConfig(workingDirectory, GRADLE_IMAGE, timeout, "",
                buildTool + " classes", buildTool + " test", 2048, 2);
    }
}
