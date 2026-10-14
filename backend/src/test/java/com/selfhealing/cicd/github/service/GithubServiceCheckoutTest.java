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
import org.springframework.web.client.RestClient;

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
