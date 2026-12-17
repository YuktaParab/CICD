package com.selfhealing.cicd.github.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import com.selfhealing.cicd.config.GithubProperties;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.selfhealing.cicd.github.GithubSession;

class GithubServiceCheckoutTest {

    @TempDir
    Path workspaceRoot;

    @Test
    void rejectsInvalidRepositoryPathBeforeCheckout() {
        GithubService service = new GithubService(RestClient.builder().build(), new GithubProperties());

        assertThrows(GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("../owner", "repo", "main",
                        workspaceRoot, mock(HttpSession.class)));
    }

    @Test
    void rejectsMissingWorkspaceRootBeforeCheckout() {
        GithubService service = new GithubService(RestClient.builder().build(), new GithubProperties());

        assertThrows(GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("owner", "repo", "main",
                        null, mock(HttpSession.class)));
    }

    @Test
    void doesNotCreateRepositoryDirectoryWhenWorkspaceIsUnavailable() throws Exception {
        Path missingRoot = workspaceRoot.resolve("missing");
        GithubService service = new GithubService(RestClient.builder().build(), new GithubProperties());

        assertThrows(GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("owner", "repo", "main",
                        missingRoot, mock(HttpSession.class)));
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(missingRoot));
    }

    @Test
    void reusesAnExistingCheckoutWhenIdentityAndBranchMatch() throws Exception {
        Path ownerDirectory = Files.createDirectories(workspaceRoot.resolve("owner"));
        Path existingTarget = Files.createDirectory(ownerDirectory.resolve("repo"));
        runGit(existingTarget, "init");
        runGit(existingTarget, "remote", "add", "origin", "https://github.com/owner/repo.git");
        runGit(existingTarget, "checkout", "-b", "main");
        Files.writeString(existingTarget.resolve("README.md"), "fixture");
        commit(existingTarget);
        String commitSha = gitOutput(existingTarget, "rev-parse", "HEAD");
        RestClient.Builder clientBuilder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://api.github.com/user/repos?per_page=100&sort=updated"))
                .andRespond(withSuccess("""
                        [{"name":"repo","owner":{"login":"owner"}}]
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repos/owner/repo/branches?per_page=100"))
                .andRespond(withSuccess(branchResponse(commitSha), MediaType.APPLICATION_JSON));
        GithubService service = new GithubService(clientBuilder.build(), new GithubProperties());
        HttpSession session = mock(HttpSession.class);
        org.mockito.Mockito.when(session.getAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE))
                .thenReturn("session-token");

        GithubService.CheckoutResult result = service.checkoutRepository("owner", "repo", "main",
                workspaceRoot, session);

        assertEquals(existingTarget.toRealPath(), result.workingDirectory());
        assertEquals(commitSha, result.commitSha());
        assertTrue(Files.isDirectory(existingTarget));
        server.verify();
    }

    @Test
    void rejectsExistingCheckoutWithUncommittedChangesWithoutChangingIt() throws Exception {
        Path ownerDirectory = Files.createDirectories(workspaceRoot.resolve("owner"));
        Path existingTarget = Files.createDirectory(ownerDirectory.resolve("repo"));
        runGit(existingTarget, "init");
        runGit(existingTarget, "remote", "add", "origin", "https://github.com/owner/repo.git");
        runGit(existingTarget, "checkout", "-b", "main");
        Files.writeString(existingTarget.resolve("README.md"), "original");
        commit(existingTarget);
        Files.writeString(existingTarget.resolve("README.md"), "kept user change");
        String commitSha = gitOutput(existingTarget, "rev-parse", "HEAD");
        RestClient.Builder clientBuilder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://api.github.com/user/repos?per_page=100&sort=updated"))
                .andRespond(withSuccess("[{\"name\":\"repo\",\"owner\":{\"login\":\"owner\"}}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repos/owner/repo/branches?per_page=100"))
                .andRespond(withSuccess(branchResponse(commitSha), MediaType.APPLICATION_JSON));
        GithubService service = new GithubService(clientBuilder.build(), new GithubProperties());

        GithubService.GithubCheckoutException exception = assertThrows(
                GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("owner", "repo", "main", workspaceRoot, session()));

        assertTrue(exception.getMessage().contains("uncommitted changes"));
        assertEquals("kept user change", Files.readString(existingTarget.resolve("README.md")));
    }

    @Test
    void rejectsExistingCheckoutWhenSelectedBranchIsDifferent() throws Exception {
        Path ownerDirectory = Files.createDirectories(workspaceRoot.resolve("owner"));
        Path existingTarget = Files.createDirectory(ownerDirectory.resolve("repo"));
        runGit(existingTarget, "init");
        runGit(existingTarget, "remote", "add", "origin", "https://github.com/owner/repo.git");
        runGit(existingTarget, "checkout", "-b", "other");
        Files.writeString(existingTarget.resolve("README.md"), "fixture");
        commit(existingTarget);
        GithubService service = authenticatedServiceWithRepositoryAndBranch();

        GithubService.GithubCheckoutException exception = assertThrows(
                GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("owner", "repo", "main", workspaceRoot, session()));

        assertTrue(exception.getMessage().contains("different checkout"));
    }

    @Test
    void rejectsExistingCheckoutWhenIdentityDoesNotMatch() throws Exception {
        Path ownerDirectory = Files.createDirectories(workspaceRoot.resolve("owner"));
        Path existingTarget = Files.createDirectory(ownerDirectory.resolve("repo"));
        runGit(existingTarget, "init");
        runGit(existingTarget, "remote", "add", "origin", "https://github.com/owner/other.git");
        runGit(existingTarget, "checkout", "-b", "main");
        GithubService service = authenticatedServiceWithRepositoryAndBranch();

        GithubService.GithubCheckoutException exception = assertThrows(
                GithubService.GithubCheckoutException.class,
                () -> service.checkoutRepository("owner", "repo", "main", workspaceRoot, session()));

        assertTrue(exception.getMessage().contains("different checkout"));
    }

    private GithubService authenticatedServiceWithRepositoryAndBranch() {
        RestClient.Builder clientBuilder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://api.github.com/user/repos?per_page=100&sort=updated"))
                .andRespond(withSuccess("[{\"name\":\"repo\",\"owner\":{\"login\":\"owner\"}}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repos/owner/repo/branches?per_page=100"))
                .andRespond(withSuccess(branchResponse("a".repeat(40)), MediaType.APPLICATION_JSON));
        return new GithubService(clientBuilder.build(), new GithubProperties());
    }

    private String branchResponse(String sha) {
        return "[{\"name\":\"main\",\"commit\":{\"sha\":\"" + sha + "\"}}]";
    }

    private HttpSession session() {
        HttpSession session = mock(HttpSession.class);
        org.mockito.Mockito.when(session.getAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE))
                .thenReturn("session-token");
        return session;
    }

    private void runGit(Path directory, String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(directory.toString());
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS),
                "git command timed out");
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
    }

    private void commit(Path directory) throws Exception {
        runGit(directory, "add", ".");
        runGit(directory, "-c", "user.name=Test", "-c", "user.email=test@example.com",
                "commit", "-m", "fixture");
    }

    private String gitOutput(Path directory, String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(directory.toString());
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "git command timed out");
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        return output.trim();
    }

    @Test
    void reportsSanitizedGitFailureAndRemovesPartialTarget() throws Exception {
        Path target = workspaceRoot.resolve("partial");
        Files.createDirectories(target);
        Files.writeString(target.resolve("partial.txt"), "partial");
        String token = "secret-token";
        ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/c",
                "echo fatal: " + token + " 1>&2 & exit /b 1");

        GithubService.GithubCheckoutException exception = assertThrows(
                GithubService.GithubCheckoutException.class,
                () -> GithubService.runGitProcess(builder, target, token, Duration.ofSeconds(10)));

        org.junit.jupiter.api.Assertions.assertTrue(exception.getMessage().contains("fatal"));
        org.junit.jupiter.api.Assertions.assertFalse(exception.getMessage().contains(token));
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(target));
    }

    @Test
    void reportsTimeoutAndRemovesPartialTarget() throws Exception {
        Path target = workspaceRoot.resolve("timed-out");
        Files.createDirectories(target);
        ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-Command",
                "Start-Sleep -Seconds 30");

        GithubService.GithubCheckoutException exception = assertThrows(
                GithubService.GithubCheckoutException.class,
                () -> GithubService.runGitProcess(builder, target, "secret-token", Duration.ofMillis(100)));

        org.junit.jupiter.api.Assertions.assertTrue(exception.getMessage().contains("timed out"));
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(target));
    }

    @Test
    void sanitizesAuthorizationHeadersAndTruncatesDiagnostics() {
        String output = "Authorization: bearer secret-token\n" + "x".repeat(2_100);

        String sanitized = GithubService.sanitizedCheckoutOutput(output, "secret-token");

        assertFalse(sanitized.contains("secret-token"));
        assertTrue(sanitized.length() <= 2_003);
    }

    @Test
    void buildsBasicGitHeaderWithoutPuttingTokenInPlainText() {
        String token = "oauth-token";

        String header = GithubService.gitAuthorizationHeader(token);

        assertEquals("Authorization: Basic eC1hY2Nlc3MtdG9rZW46b2F1dGgtdG9rZW4=", header);
        assertFalse(header.contains(token));
    }

    @Test
    void requestsRepositoryScopeForOAuthGitAccess() {
        GithubProperties properties = new GithubProperties();
        GithubService service = new GithubService(RestClient.builder().build(), properties);

        assertTrue(service.buildLoginUrl("state").contains("scope=read:user%20repo"));
    }
}
