package com.selfhealing.cicd.docker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

@Service
public class DockerExecutionService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Set<String> PROTECTED_NAMES = Set.of(".env", "id_rsa");
    private final DockerManager dockerManager;

    public DockerExecutionService(DockerManager dockerManager) {
        this.dockerManager = dockerManager;
    }

    public DockerExecutionResult verify(Path workingDirectory) {
        return verify(workingDirectory, Duration.ofMinutes(5));
    }

    public DockerExecutionResult verify(Path workingDirectory, Duration timeout) {
        long started = System.nanoTime();
        if (workingDirectory == null || !Files.isDirectory(workingDirectory)) {
            return DockerExecutionResult.failure("DOCKER_STARTUP",
                    "An existing isolated working directory is required.", elapsed(started));
        }
        SecurityCheck security = securityCheck(workingDirectory);
        if (!security.passed()) {
            return new DockerExecutionResult(false, -1, false, false, false, "", "",
                    "SECURITY", elapsed(started), security.reason());
        }
        boolean mavenProject = Files.isRegularFile(workingDirectory.resolve("pom.xml"));
        boolean build = mavenProject || hasScript(workingDirectory, "build");
        boolean tests = mavenProject || hasScript(workingDirectory, "test");
        if (!dockerManager.isDockerAvailable()) {
            return DockerExecutionResult.failure("DOCKER_STARTUP",
                    "Docker is unavailable.", elapsed(started));
        }

        DockerConfig config;
        try {
            config = mavenProject
                    ? new DockerConfig(workingDirectory, "maven:3.9-eclipse-temurin-21",
                            timeout, "", "mvn -B -DskipTests package", "mvn -B test", 2048, 2)
                    : new DockerConfig(workingDirectory, "node:22-alpine", timeout,
                            "npm install --ignore-scripts", "npm run build", "npm test", 1024, 1);
        } catch (IllegalArgumentException exception) {
            return DockerExecutionResult.failure("DOCKER_STARTUP", exception.getMessage(), elapsed(started));
        }
        DockerManager.DockerRunResult run = dockerManager.execute(config, build, tests);
        boolean buildPassed = !build;
        boolean testsPassed = !tests;
        if (run.timedOut()) {
            return new DockerExecutionResult(false, -1, buildPassed, testsPassed, true,
                    run.stdout(), run.stderr(), "TIMEOUT", elapsed(started),
                    "Docker verification exceeded its timeout.");
        }
        if (run.exitCode() != 0) {
            String stage = build ? "BUILD" : tests ? "TEST" : "DEPENDENCY_INSTALL";
            return new DockerExecutionResult(false, run.exitCode(), buildPassed, testsPassed, true,
                    run.stdout(), run.stderr(), stage, elapsed(started),
                    mavenProject ? "Deterministic Maven verification command failed."
                            : "Deterministic Node verification command failed.");
        }
        return new DockerExecutionResult(true, 0, true, true, true,
                run.stdout(), run.stderr(), null, elapsed(started), null);
    }

    public SecurityCheck securityCheck(Path workingDirectory) {
        try (Stream<Path> files = Files.walk(workingDirectory)) {
            for (Path path : files.filter(Files::isRegularFile).toList()) {
                String name = path.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (PROTECTED_NAMES.contains(lower) || lower.startsWith(".env.")
                        || lower.endsWith(".pem") || lower.endsWith(".key")) {
                    return new SecurityCheck(false, "Protected secret or private-key file detected: " + name);
                }
                if (!isTextCandidate(lower)) {
                    continue;
                }
                String content = Files.readString(path);
                if (content.matches("(?s).*\\b(?:OPENROUTER_API_KEY|GITHUB_CLIENT_SECRET|AWS_SECRET_ACCESS_KEY)\\s*=\\s*[^\\s]+.*")) {
                    return new SecurityCheck(false, "Possible hardcoded secret detected in: " + name);
                }
            }
            return new SecurityCheck(true, null);
        } catch (IOException exception) {
            return new SecurityCheck(false, "Security scan could not read the working directory.");
        }
    }

    private boolean hasScript(Path workingDirectory, String script) {
        Path packageJson = workingDirectory.resolve("package.json");
        if (!Files.isRegularFile(packageJson)) {
            return false;
        }
        try {
            JsonNode scripts = OBJECT_MAPPER.readTree(packageJson.toFile()).path("scripts");
            return scripts.has(script) && scripts.path(script).isTextual()
                    && !scripts.path(script).asText().isBlank();
        } catch (IOException exception) {
            return false;
        }
    }

    private boolean isTextCandidate(String name) {
        return name.endsWith(".js") || name.endsWith(".jsx") || name.endsWith(".ts")
                || name.endsWith(".tsx") || name.endsWith(".json") || name.endsWith(".yml")
                || name.endsWith(".yaml") || name.endsWith(".properties") || name.equals("pom.xml");
    }

    private long elapsed(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    public record SecurityCheck(boolean passed, String reason) {
    }
}
