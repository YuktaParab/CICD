package com.selfhealing.cicd.github.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfhealing.cicd.config.GithubProperties;
import com.selfhealing.cicd.github.GithubSession;
import com.selfhealing.cicd.github.model.GithubBranch;
import com.selfhealing.cicd.github.model.GithubRepository;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class GithubService {

    private static final Logger LOGGER = LoggerFactory.getLogger(GithubService.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final RestClient githubClient;
    private final GithubProperties properties;

    public GithubService(RestClient githubClient, GithubProperties properties) {
        this.githubClient = githubClient;
        this.properties = properties;
    }

    public boolean isConfigured() {
        return hasText(properties.getClientId()) && hasText(properties.getClientSecret())
                && hasText(properties.getRedirectUri());
    }

    public String buildLoginUrl(String state) {
        return "https://github.com/login/oauth/authorize?client_id=" + encode(properties.getClientId())
                + "&redirect_uri=" + encode(properties.getRedirectUri())
                + "&scope=read:user%20repo"
                + "&state=" + encode(state);
    }

    public void authenticate(String code, HttpSession session) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("client_id", properties.getClientId());
            form.add("client_secret", properties.getClientSecret());
            form.add("code", code);
            form.add("redirect_uri", properties.getRedirectUri());

            GithubTokenResponse token = RestClient.create("https://github.com")
                    .post()
                    .uri("https://github.com/login/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(GithubTokenResponse.class);

            if (token == null || !hasText(token.accessToken())) {
                throw new GithubApiException("GitHub did not return an access token.");
            }
            LOGGER.info("GitHub token exchange succeeded");
            session.setAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE, token.accessToken());
        } catch (RestClientResponseException exception) {
            LOGGER.warn("GitHub token exchange returned HTTP {}: {}", exception.getStatusCode().value(),
                    safeErrorMessage(exception));
            throw exception;
        }
    }

    public List<GithubRepository> getRepositories(HttpSession session) {
        try {
            return Arrays.asList(githubClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/user/repos")
                            .queryParam("per_page", 100)
                            .queryParam("sort", "updated")
                            .build())
                    .headers(headers -> headers.setBearerAuth(accessToken(session)))
                    .retrieve()
                    .body(GithubRepository[].class));
        } catch (RestClientResponseException exception) {
            LOGGER.warn("GitHub repositories API returned HTTP {}: {}", exception.getStatusCode().value(),
                    safeErrorMessage(exception));
            throw exception;
        }
    }

    public List<GithubBranch> getBranches(String owner, String repo, HttpSession session) {
        GithubBranch[] branches;
        try {
            branches = githubClient.get()
                    .uri("/repos/{owner}/{repo}/branches?per_page=100", owner, repo)
                    .headers(headers -> headers.setBearerAuth(accessToken(session)))
                    .retrieve()
                    .body(GithubBranch[].class);
        } catch (RestClientResponseException exception) {
            LOGGER.warn("GitHub branches API returned HTTP {}: {}", exception.getStatusCode().value(),
                    safeErrorMessage(exception));
            throw exception;
        }
        return branches == null ? List.of() : Arrays.asList(branches);
    }

    public CheckoutResult checkoutRepository(String owner, String repo, String branch,
            Path workspaceRoot, HttpSession session) {
        validateSegment(owner, "owner");
        validateSegment(repo, "repo");
        validateBranch(branch);
        Path canonicalRoot = canonicalWorkspaceRoot(workspaceRoot);

        String token = accessToken(session);
        boolean repositoryAccessible = getRepositories(session).stream()
                .anyMatch(repository -> repository.owner() != null
                        && owner.equals(repository.owner().login())
                        && repo.equals(repository.name()));
        GithubBranch selectedBranch = getBranches(owner, repo, session).stream()
                .filter(candidate -> branch.equals(candidate.name()))
                .findFirst()
                .orElse(null);
        if (!repositoryAccessible || selectedBranch == null
                || selectedBranch.commit() == null || !hasText(selectedBranch.commit().sha())) {
            throw new GithubCheckoutException("Repository or branch is not available.");
        }
        String expectedCommitSha = selectedBranch.commit().sha();

        Path target;
        try {
            Path ownerDirectory = canonicalRoot.resolve(owner).normalize();
            if (!ownerDirectory.startsWith(canonicalRoot)) {
                throw new GithubCheckoutException("Repository workspace is not allowed.");
            }
            Files.createDirectories(ownerDirectory);
            if (!ownerDirectory.toRealPath().startsWith(canonicalRoot)) {
                throw new GithubCheckoutException("Repository workspace is not allowed.");
            }
            target = ownerDirectory.resolve(repo).normalize();
            if (!target.startsWith(canonicalRoot)) {
                throw new GithubCheckoutException("Repository workspace is not allowed.");
            }
            if (Files.exists(target)) {
                Path canonicalTarget = target.toRealPath();
                if (!canonicalTarget.startsWith(canonicalRoot)
                        || !matchesExistingCheckout(canonicalTarget, owner, repo, branch)) {
                    throw new GithubCheckoutException(
                            "Repository workspace is already in use by a different checkout. "
                                    + "Choose another workspace root; the existing repository was not changed.");
                }
                String actualCommitSha = gitMetadata(canonicalTarget, "rev-parse", "HEAD");
                if (!expectedCommitSha.equals(actualCommitSha)) {
                    throw new GithubCheckoutException("Checkout/source mismatch: the existing "
                            + owner + "/" + repo + " checkout is at commit " + actualCommitSha
                            + " but branch " + branch + " points to " + expectedCommitSha
                            + ". Preserve its changes and use a clean workspace for this branch.");
                }
                String changes = gitMetadata(canonicalTarget, "status", "--porcelain",
                        "--untracked-files=all", "--ignored=traditional");
                if (!changes.isBlank()) {
                    throw new GithubCheckoutException("Checkout/source mismatch: the existing "
                            + owner + "/" + repo + " workspace contains uncommitted changes. "
                            + "Preserve them and use a clean workspace before verification.");
                }
                return new CheckoutResult(owner + "/" + repo, branch, actualCommitSha, canonicalTarget);
            }
        } catch (GithubCheckoutException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new GithubCheckoutException("Repository workspace is not available.", exception);
        }

        ensureGitAvailable();
        runGitClone(owner, repo, branch, target, token);
        String actualCommitSha = gitMetadata(target, "rev-parse", "HEAD");
        if (!expectedCommitSha.equals(actualCommitSha)) {
            deleteCheckoutTarget(target);
            throw new GithubCheckoutException("Checkout/source mismatch: branch " + branch
                    + " moved during checkout. Expected commit " + expectedCommitSha
                    + " but cloned " + actualCommitSha + ".");
        }
        return new CheckoutResult(owner + "/" + repo, branch, actualCommitSha,
                target.toAbsolutePath().normalize());
    }

    private boolean matchesExistingCheckout(Path target, String owner, String repo, String branch) {
        String remote = gitMetadata(target, "remote", "get-url", "origin");
        String currentBranch = gitMetadata(target, "branch", "--show-current");
        return normalizedRemote(remote).equals(normalizedRemote("https://github.com/" + owner + "/" + repo + ".git"))
                && branch.equals(currentBranch);
    }

    private String gitMetadata(Path target, String... arguments) {
        List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(target.toString());
        command.addAll(List.of(arguments));
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) {
                if (process != null) {
                    process.destroyForcibly();
                }
                return "";
            }
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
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

    private String normalizedRemote(String remote) {
        String value = remote == null ? "" : remote.trim();
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.endsWith(".git")) {
            value = value.substring(0, value.length() - 4);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private Path canonicalWorkspaceRoot(Path workspaceRoot) {
        if (workspaceRoot == null) {
            throw new GithubCheckoutException("Repository workspace is not configured.");
        }
        try {
            Path canonicalRoot = workspaceRoot.toRealPath();
            if (!Files.isDirectory(canonicalRoot)) {
                throw new GithubCheckoutException("Repository workspace is not configured.");
            }
            return canonicalRoot;
        } catch (IOException exception) {
            throw new GithubCheckoutException("Repository workspace is not available.", exception);
        }
    }

    private void ensureGitAvailable() {
        ProcessBuilder builder = new ProcessBuilder("git", "--version")
                .redirectErrorStream(true);
        try {
            Process process = builder.start();
            if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new GithubCheckoutException("Git checkout is unavailable.");
            }
        } catch (IOException exception) {
            throw new GithubCheckoutException("Git checkout is unavailable.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new GithubCheckoutException("Git checkout is unavailable.", exception);
        }
    }

    private void runGitClone(String owner, String repo, String branch, Path target, String token) {
        ProcessBuilder builder = new ProcessBuilder(
                "git", "clone", "--branch", branch, "--single-branch",
                "https://github.com/" + owner + "/" + repo + ".git", target.toString());
        runGitProcess(builder, target, token, Duration.ofMinutes(5));
    }

    static void runGitProcess(ProcessBuilder builder, Path target, String token, Duration timeout) {
        builder.environment().put("GIT_CONFIG_COUNT", "1");
        builder.environment().put("GIT_CONFIG_KEY_0", "http.extraheader");
        builder.environment().put("GIT_CONFIG_VALUE_0", gitAuthorizationHeader(token));
        Process process = null;
        Thread outputReader = null;
        StringBuilder output = new StringBuilder();
        boolean completedSuccessfully = false;
        try {
            process = builder.redirectErrorStream(true).start();
            Process runningProcess = process;
            outputReader = Thread.startVirtualThread(() -> readOutput(runningProcess, output));
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                joinOutput(outputReader);
                throw new GithubCheckoutException("Repository checkout timed out: "
                        + sanitizedCheckoutOutput(output.toString(), token));
            }
            joinOutput(outputReader);
            if (process.exitValue() != 0) {
                throw new GithubCheckoutException("Repository checkout failed: "
                        + sanitizedCheckoutOutput(output.toString(), token));
            }
            completedSuccessfully = true;
        } catch (IOException exception) {
            throw new GithubCheckoutException("Repository checkout could not start.", exception);
        } catch (InterruptedException exception) {
            if (process != null) {
                process.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            throw new GithubCheckoutException("Repository checkout was interrupted.");
        } finally {
            if (!completedSuccessfully) {
                deleteCheckoutTarget(target);
            }
        }
    }

    static String gitAuthorizationHeader(String token) {
        if (token == null || token.isBlank()) {
            throw new GithubCheckoutException("GitHub authentication is unavailable.");
        }
        String credentials = "x-access-token:" + token;
        String encodedCredentials = Base64.getEncoder()
                .encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return "Authorization: Basic " + encodedCredentials;
    }

    private static void readOutput(Process process, StringBuilder output) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (output) {
                    output.append(line).append(System.lineSeparator());
                }
            }
        } catch (IOException ignored) {
            // The process result remains the source of truth for checkout status.
        }
    }

    private static void joinOutput(Thread outputReader) throws InterruptedException {
        if (outputReader != null) {
            outputReader.join(5_000);
        }
    }

    static String sanitizedCheckoutOutput(String output, String token) {
        String sanitized = output == null ? "" : output;
        if (token != null && !token.isBlank()) {
            sanitized = sanitized.replace(token, "[REDACTED]");
        }
        sanitized = sanitized.replaceAll("(?i)authorization\\s*:\\s*(?:bearer|basic)\\s+\\S+",
                "Authorization: [REDACTED]");
        if (sanitized.isBlank()) {
            return "no diagnostic output returned";
        }
        return sanitized.length() > 2_000 ? sanitized.substring(0, 2_000) + "..." : sanitized;
    }

    private static void deleteCheckoutTarget(Path target) {
        if (target == null || !Files.exists(target)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(target)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Do not mask the checkout failure with cleanup details.
                }
            });
        } catch (IOException ignored) {
            // Do not mask the checkout failure with cleanup details.
        }
    }

    private void validateSegment(String value, String field) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")) {
            throw new GithubCheckoutException("Invalid repository " + field + ".");
        }
    }

    private void validateBranch(String branch) {
        if (branch == null || branch.isBlank() || branch.startsWith("-")
                || branch.contains("..") || branch.contains("//")
                || branch.endsWith("/") || branch.endsWith(".")
                || branch.contains("@{") || branch.chars().anyMatch(Character::isISOControl)) {
            throw new GithubCheckoutException("Invalid repository branch.");
        }
    }

    public void clearSession(HttpSession session) {
        session.removeAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE);
    }

    private String accessToken(HttpSession session) {
        Object token = session.getAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE);
        if (!(token instanceof String value) || !hasText(value)) {
            throw new GithubAuthenticationException("GitHub session is missing or expired.");
        }
        return value;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public String safeErrorMessage(Exception exception) {
        if (exception instanceof RestClientResponseException responseException) {
            return safeResponseError(responseException.getResponseBodyAsString());
        }
        return sanitize(exception.getMessage());
    }

    private static String safeResponseError(String responseBody) {
        try {
            JsonNode response = OBJECT_MAPPER.readTree(responseBody);
            String error = response.path("error").asText("");
            String description = response.path("error_description").asText("");
            String message = response.path("message").asText("");
            String details = !error.isBlank() ? error : !message.isBlank() ? message : description;
            return sanitize(details);
        } catch (Exception ignored) {
            return "GitHub returned an error response";
        }
    }

    private static String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "no error details returned";
        }
        return message.replaceAll("(?i)(client_secret|access_token|token|code|cookie|session)", "[REDACTED]");
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8);
    }

    private record GithubTokenRequest(String clientId, String clientSecret, String code, String redirectUri) {
    }

    public record CheckoutResult(String repository, String branch, String commitSha, Path workingDirectory) {
    }

    private record GithubTokenResponse(@com.fasterxml.jackson.annotation.JsonProperty("access_token") String accessToken) {
    }

    public static class GithubAuthenticationException extends RuntimeException {
        public GithubAuthenticationException(String message) {
            super(message);
        }
    }

    public static class GithubApiException extends RuntimeException {
        public GithubApiException(String message) {
            super(message);
        }
    }

    public static class GithubCheckoutException extends RuntimeException {
        public GithubCheckoutException(String message) {
            super(message);
        }

        public GithubCheckoutException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
