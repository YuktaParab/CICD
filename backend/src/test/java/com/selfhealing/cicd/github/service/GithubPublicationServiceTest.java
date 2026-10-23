package com.selfhealing.cicd.github.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class GithubPublicationServiceTest {

    @Test
    void requiresExplicitApprovalBeforeAnyGitHubRequest() {
        GithubPublicationService service = new GithubPublicationService(
                RestClient.builder().build(), new VerifiedRepairRegistry());

        GithubPublicationService.PublicationRequest request =
                new GithubPublicationService.PublicationRequest(false, "repair-id",
                        "owner/repo", "owner", "repo", "main", "repair-fix",
                        "Repair commit", "Repair pull request", "Verified repair");

        assertThrows(GithubPublicationService.GithubPublicationException.class,
                () -> service.publish(request, mock(HttpSession.class)));
    }

    @Test
    void requiresServerIssuedVerifiedRepair() {
        GithubPublicationService service = new GithubPublicationService(
                RestClient.builder().build(), new VerifiedRepairRegistry());

        GithubPublicationService.PublicationRequest request =
                new GithubPublicationService.PublicationRequest(true, "missing-id",
                        "owner/repo", "owner", "repo", "main", "repair/fix",
                        "Repair commit", "Repair pull request", "Verified repair");

        assertThrows(GithubPublicationService.GithubPublicationException.class,
                () -> service.publish(request, mock(HttpSession.class)));
    }
}
