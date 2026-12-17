package com.selfhealing.cicd.docker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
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
    private static final int MAX_JAVA_SOURCES = 200;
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
        boolean gradleProject = hasGradleBuildFile(workingDirectory);
        if (!mavenProject && !gradleProject
                && (Files.isRegularFile(workingDirectory.resolve("code.java"))
                        || !Files.isRegularFile(workingDirectory.resolve("package.json"))
                        || !hasNodeVerificationScript(workingDirectory) && hasAnyJavaSource(workingDirectory))) {
            return verifyStandaloneJava(workingDirectory, timeout, started);
        }
        boolean build = mavenProject || gradleProject || hasScript(workingDirectory, "build");
        boolean tests = mavenProject || gradleProject || hasScript(workingDirectory, "test");
        if (!build && !tests) {
            return new DockerExecutionResult(false, -1, false, false, true, "", "",
                    "NO_VERIFICATION", elapsed(started),
                    "No pom.xml or package.json build/test script was found, so the repair cannot be verified.");
        }

        DockerConfig config;
        try {
            config = mavenProject
                    ? new DockerConfig(workingDirectory, "maven:3.9-eclipse-temurin-21",
                            timeout, "", "mvn -o -B -DskipTests package", "mvn -o -B test", 2048, 2)
                    : gradleProject
                            ? DockerConfig.gradleDefaults(workingDirectory, timeout)
                            : new DockerConfig(workingDirectory, "node:22-alpine", timeout,
                                    "npm install --ignore-scripts", "npm run build", "npm test", 1024, 1);
        } catch (IllegalArgumentException exception) {
            return DockerExecutionResult.failure("DOCKER_STARTUP", exception.getMessage(), elapsed(started));
        }
        DockerExecutionResult unavailable = runtimeUnavailable(config, started);
        if (unavailable != null) {
            return unavailable;
        }
        String verificationCommand = dockerManager.verificationCommand(config, build, tests);
        DockerManager.DockerRunResult run = dockerManager.execute(config, build, tests);
        boolean buildPassed = !build;
        boolean testsPassed = !tests;
        if (run.timedOut()) {
            return new DockerExecutionResult(false, -1, buildPassed, testsPassed, true,
                    run.stdout(), run.stderr(), "TIMEOUT", elapsed(started),
                    "Docker verification exceeded its timeout.", List.of(), verificationCommand);
        }
        if (run.exitCode() != 0) {
            String combinedOutput = (run.stdout() == null ? "" : run.stdout()) + "\n"
                    + (run.stderr() == null ? "" : run.stderr());
            if (mavenProject) {
                String dependencyFailure = mavenDependencyFailure(workingDirectory, combinedOutput);
                if (dependencyFailure != null) {
                    return new DockerExecutionResult(false, run.exitCode(), false, false, true,
                            run.stdout(), run.stderr(), "DEPENDENCY_UNAVAILABLE", elapsed(started),
                            dependencyFailure, List.of(), verificationCommand);
                }
                String stage = mavenTestFailure(combinedOutput) ? "TEST" : "BUILD";
                boolean buildDidPass = "TEST".equals(stage);
                return new DockerExecutionResult(false, run.exitCode(), buildDidPass, false, true,
                        run.stdout(), run.stderr(), stage, elapsed(started),
                        "Maven " + ("TEST".equals(stage) ? "tests" : "build")
                                + " verification command failed.", List.of(), verificationCommand);
            }
            if (gradleProject) {
                boolean dependencyFailure = gradleDependencyFailure(combinedOutput);
                if (dependencyFailure) {
                    return new DockerExecutionResult(false, run.exitCode(), false, false, true,
                            run.stdout(), run.stderr(), "DEPENDENCY_UNAVAILABLE", elapsed(started),
                            "Gradle dependencies are unavailable or could not be resolved.",
                            List.of(), verificationCommand);
                }
                String stage = gradleTestFailure(combinedOutput) ? "TEST" : "BUILD";
                boolean buildDidPass = "TEST".equals(stage);
                return new DockerExecutionResult(false, run.exitCode(), buildDidPass, false, true,
                        run.stdout(), run.stderr(), stage, elapsed(started),
                        "Gradle " + ("TEST".equals(stage) ? "tests" : "build")
                                + " verification command failed.", List.of(), verificationCommand);
            }
            String stage = build ? "BUILD" : tests ? "TEST" : "DEPENDENCY_INSTALL";
            return new DockerExecutionResult(false, run.exitCode(), buildPassed, testsPassed, true,
                    run.stdout(), run.stderr(), stage, elapsed(started),
                    "Deterministic Node verification command failed.", List.of(), verificationCommand);
        }
        return new DockerExecutionResult(true, 0, true, true, true,
                run.stdout(), run.stderr(), null, elapsed(started), null, List.of(), verificationCommand);
    }

    private DockerExecutionResult verifyStandaloneJava(Path workingDirectory, Duration timeout, long started) {
        if (!Files.isRegularFile(workingDirectory.resolve("code.java"))) {
            return noVerification("Checkout/source mismatch: expected standalone Java source code.java "
                    + "was not found at the repository root.", started);
        }
        List<String> sources;
        try {
            sources = javaSources(workingDirectory);
        } catch (IOException exception) {
            return noVerification("Java sources could not be listed for compilation.", started);
        }
        if (sources.isEmpty()) {
            return noVerification("Checkout/source mismatch: expected Java source code.java was not included "
                    + "in the standalone compilation source set.", started);
        }
        if (!sources.contains("code.java")) {
            return noVerification("Checkout/source mismatch: expected Java source code.java was not included "
                    + "in the standalone compilation source set.", started);
        }
        if (sources.size() > MAX_JAVA_SOURCES) {
            return noVerification("Too many standalone Java sources to compile reliably (" + sources.size()
                    + " > " + MAX_JAVA_SOURCES + ").", started);
        }
        DockerConfig config;
        try {
            config = DockerConfig.javacDefaults(workingDirectory, timeout, sources);
        } catch (IllegalArgumentException exception) {
            return noVerification(exception.getMessage(), started);
        }
        DockerExecutionResult unavailable = runtimeUnavailable(config, started);
        if (unavailable != null) {
            return unavailable;
        }
        String verificationCommand = config.buildCommand();
        DockerManager.DockerRunResult run = dockerManager.execute(config, true, false);
        if (run.timedOut()) {
            return new DockerExecutionResult(false, -1, false, false, true, run.stdout(), run.stderr(),
                    "TIMEOUT", elapsed(started), "Java compilation exceeded its timeout.",
                    sources, verificationCommand);
        }
        if (run.exitCode() != 0) {
            return new DockerExecutionResult(false, run.exitCode(), false, false, true, run.stdout(),
                    run.stderr(), "BUILD", elapsed(started), "Java compilation (javac) failed.",
                    sources, verificationCommand);
        }
        // Compilation is the only check for standalone production sources; test sources are never
        // compiled without a build system and their dependencies.
        String warning = hasStandaloneTestSources(workingDirectory)
                ? "Production Java sources compiled; standalone test sources were not executed because "
                        + "there is no Maven or Gradle configuration."
                : null;
        return new DockerExecutionResult(true, 0, true, false, true,
                run.stdout(), run.stderr(), null, elapsed(started), warning, sources, verificationCommand);
    }

    private DockerExecutionResult runtimeUnavailable(DockerConfig config, long started) {
        if (!dockerManager.isDockerAvailable()) {
            return DockerExecutionResult.failure("DOCKER_STARTUP",
                    "Docker is unavailable. Start Docker Desktop and wait until its engine is running.",
                    elapsed(started));
        }
        if (!dockerManager.isImageAvailable(config.image())) {
            return DockerExecutionResult.failure("DOCKER_STARTUP", "Docker image " + config.image()
                    + " is not available locally. Run: docker pull " + config.image(), elapsed(started));
        }
        return null;
    }

    private List<String> javaSources(Path workingDirectory) throws IOException {
        try (Stream<Path> files = Files.walk(workingDirectory)) {
            return files.filter(Files::isRegularFile)
                    .map(path -> workingDirectory.relativize(path).toString().replace('\\', '/'))
                    .filter(path -> path.endsWith(".java"))
                    .filter(path -> !path.matches("(^|.*/)(src/test/.*|test/.*|.*Test\\.java)$"))
                    .filter(path -> !path.matches("(^|.*/)(\\.git|node_modules|target|build|out)/.*"))
                    .sorted()
                    .toList();
        }
    }

    private boolean hasStandaloneTestSources(Path workingDirectory) {
        try (Stream<Path> files = Files.walk(workingDirectory)) {
            return files.filter(Files::isRegularFile)
                    .map(path -> workingDirectory.relativize(path).toString().replace('\\', '/'))
                    .anyMatch(path -> path.matches("(^|.*/)(src/test/.*|test/.*|.*Test\\.java)$"));
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private boolean hasGradleBuildFile(Path workingDirectory) {
        return Files.isRegularFile(workingDirectory.resolve("build.gradle"))
                || Files.isRegularFile(workingDirectory.resolve("build.gradle.kts"))
                || Files.isRegularFile(workingDirectory.resolve("settings.gradle"))
                || Files.isRegularFile(workingDirectory.resolve("settings.gradle.kts"));
    }

    private boolean hasNodeVerificationScript(Path workingDirectory) {
        return hasScript(workingDirectory, "build") || hasScript(workingDirectory, "test");
    }

    private boolean hasAnyJavaSource(Path workingDirectory) {
        try (Stream<Path> files = Files.walk(workingDirectory)) {
            return files.anyMatch(path -> Files.isRegularFile(path)
                    && path.getFileName().toString().endsWith(".java"));
        } catch (IOException exception) {
            return false;
        }
    }

    private String mavenDependencyFailure(Path workingDirectory, String output) {
        String lower = output.toLowerCase(Locale.ROOT);
        boolean junitMissing = lower.contains("package org.junit") || lower.contains("import org.junit")
                || lower.contains("cannot find symbol")
                && (lower.contains("org.junit") || lower.contains("jupiter"));
        if (junitMissing) {
            try {
                String pom = Files.readString(workingDirectory.resolve("pom.xml")).toLowerCase(Locale.ROOT);
                if (!pom.contains("junit")) {
                    return "JUnit dependency is not declared in pom.xml.";
                }
            } catch (IOException ignored) {
                return "Maven JUnit dependency could not be inspected.";
            }
            return "JUnit dependency could not be resolved by Maven in offline mode. "
                    + "The required JUnit artifact or plugin is missing from the local Maven cache.";
        }
        boolean offlineResolutionFailure = lower.contains("could not resolve dependencies")
                || lower.contains("could not find artifact")
                || lower.contains("failure to find")
                || lower.contains("dependencyresolutionexception")
                || lower.contains("non-resolvable")
                || lower.contains("not found in the local repository")
                || lower.contains("not cached in local repository")
                || lower.contains("could not transfer artifact")
                || lower.contains("plugin could not be resolved");
        if (offlineResolutionFailure) {
            return "Maven dependencies are unavailable in offline mode. "
                    + "The required artifact or plugin is missing from the local Maven cache.";
        }
        return null;
    }

    private boolean mavenTestFailure(String output) {
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("tests run:")
                || lower.contains("there are test failures")
                || lower.contains("surefire")
                || lower.contains("failsafe")
                || lower.contains("test failure");
    }

    private boolean gradleDependencyFailure(String output) {
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("could not resolve")
                || lower.contains("could not find")
                || lower.contains("dependency resolution")
                || lower.contains("no cached version")
                || lower.contains("plugin with id")
                && lower.contains("not found");
    }

    private boolean gradleTestFailure(String output) {
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("test")
                && (lower.contains("failed")
                        || lower.contains("failure")
                        || lower.contains("exception"));
    }

    private DockerExecutionResult noVerification(String reason, long started) {
        return new DockerExecutionResult(false, -1, false, false, true, "", "",
                "NO_VERIFICATION", elapsed(started), reason);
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
