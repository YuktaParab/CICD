package com.selfhealing.cicd.github.service;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.selfhealing.cicd.github.GithubSession;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class GithubPublicationService {

    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]*$");

    private final RestClient githubClient;
    private final VerifiedRepairRegistry registry;

    public GithubPublicationService(RestClient githubClient, VerifiedRepairRegistry registry) {
        this.githubClient = githubClient;
        this.registry = registry;
    }

    public PublicationResult publish(PublicationRequest request, HttpSession session) {
        validate(request);
        VerifiedRepairRegistry.VerifiedRepair verified = registry.get(request.publicationId());
        if (verified == null || !request.repository().equals(verified.repository())) {
            throw new GithubPublicationException("The verified repair is missing or no longer available.");
        }
        String token = accessToken(session);
        try {
            String baseSha = refSha(request.owner(), request.repo(), request.baseBranch(), token);
            String ref = "refs/heads/" + request.repairBranch();
            createRef(request.owner(), request.repo(), ref, baseSha, token);
            String blobSha = createBlob(request.owner(), request.repo(), verified.replacementContent(), token);
            String baseTreeSha = commitTreeSha(request.owner(), request.repo(), baseSha, token);
            String treeSha = createTree(request, verified.filePath(), baseTreeSha, blobSha, token);
            String commitSha = createCommit(request, treeSha, baseSha, token);
            updateRef(request.owner(), request.repo(), request.repairBranch(), commitSha, token);
            PullRequestResponse pullRequest = createPullRequest(request, token);
            registry.remove(request.publicationId());
            return new PublicationResult(request.repairBranch(), commitSha, pullRequest.url());
        } catch (RestClientResponseException exception) {
            throw new GithubPublicationException("GitHub publication failed after branch creation.", exception);
        }
    }

    private String refSha(String owner, String repo, String branch, String token) {
        Map<?, ?> response = githubClient.get()
                .uri("/repos/{owner}/{repo}/git/ref/heads/{branch}", owner, repo, branch)
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve().body(Map.class);
        return nestedText(response, "object", "sha", "GitHub did not return the selected branch commit.");
    }

    private void createRef(String owner, String repo, String ref, String sha, String token) {
        githubClient.post()
                .uri("/repos/{owner}/{repo}/git/refs", owner, repo)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("ref", ref, "sha", sha))
                .retrieve().toBodilessEntity();
    }

    private String createBlob(String owner, String repo, String content, String token) {
        Map<?, ?> response = githubClient.post()
                .uri("/repos/{owner}/{repo}/git/blobs", owner, repo)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("content", content, "encoding", "utf-8"))
                .retrieve().body(Map.class);
        return text(response, "sha", "GitHub did not return the repair blob.");
    }

    private String commitTreeSha(String owner, String repo, String commitSha, String token) {
        Map<?, ?> response = githubClient.get()
                .uri("/repos/{owner}/{repo}/git/commits/{sha}", owner, repo, commitSha)
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve().body(Map.class);
        return nestedText(response, "tree", "sha", "GitHub did not return the base tree.");
    }

    private String createTree(PublicationRequest request, String filePath, String baseTreeSha,
            String blobSha, String token) {
        Map<String, Object> entry = Map.of(
                "path", filePath,
                "mode", "100644",
                "type", "blob",
                "sha", blobSha);
        Map<?, ?> response = githubClient.post()
                .uri("/repos/{owner}/{repo}/git/trees", request.owner(), request.repo())
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("base_tree", baseTreeSha, "tree", List.of(entry)))
                .retrieve().body(Map.class);
        return text(response, "sha", "GitHub did not return the repair tree.");
    }

    private String createCommit(PublicationRequest request, String treeSha, String parentSha, String token) {
        Map<?, ?> response = githubClient.post()
                .uri("/repos/{owner}/{repo}/git/commits", request.owner(), request.repo())
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("message", request.commitMessage(), "tree", treeSha, "parents", List.of(parentSha)))
                .retrieve().body(Map.class);
        return text(response, "sha", "GitHub did not return the repair commit.");
    }

    private void updateRef(String owner, String repo, String branch, String commitSha, String token) {
        githubClient.patch()
                .uri("/repos/{owner}/{repo}/git/refs/heads/{branch}", owner, repo, branch)
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("sha", commitSha, "force", false))
                .retrieve().toBodilessEntity();
    }

    private PullRequestResponse createPullRequest(PublicationRequest request, String token) {
        Map<?, ?> response = githubClient.post()
                .uri("/repos/{owner}/{repo}/pulls", request.owner(), request.repo())
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", request.pullRequestTitle(), "head", request.repairBranch(),
                        "base", request.baseBranch(), "body", request.pullRequestBody()))
                .retrieve().body(Map.class);
        return new PullRequestResponse(text(response, "html_url", "GitHub did not return the pull request URL."));
    }

    private void validate(PublicationRequest request) {
        if (request == null || !request.approved()) {
            throw new GithubPublicationException("Explicit publication approval is required.");
        }
        if (!validName(request.owner()) || !validName(request.repo())
                || !validBranch(request.baseBranch()) || !validBranch(request.repairBranch())) {
            throw new GithubPublicationException("Publication repository or branch is invalid.");
        }
        if (!((request.owner() + "/" + request.repo()).equals(request.repository()))) {
            throw new GithubPublicationException("Publication repository identity does not match.");
        }
        if (request.publicationId() == null || request.publicationId().isBlank()
                || request.commitMessage() == null || request.commitMessage().isBlank()
                || request.pullRequestTitle() == null || request.pullRequestTitle().isBlank()) {
            throw new GithubPublicationException("Publication approval and messages are required.");
        }
    }

    private boolean validName(String value) {
        return value != null && NAME.matcher(value).matches();
    }

    private boolean validBranch(String value) {
        if (value == null || value.isBlank() || value.startsWith("-")
                || value.contains("..") || value.contains("//") || value.endsWith("/")
                || value.endsWith(".") || value.contains("@{")
                || value.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        for (String segment : value.split("/")) {
            if (segment.isBlank() || segment.startsWith(".") || segment.endsWith(".lock")) {
                return false;
            }
        }
        return true;
    }

    private String accessToken(HttpSession session) {
        Object token = session == null ? null : session.getAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE);
        if (!(token instanceof String value) || value.isBlank()) {
            throw new GithubPublicationException("GitHub authentication is unavailable.");
        }
        return value;
    }

    private String text(Map<?, ?> response, String key, String message) {
        Object value = response == null ? null : response.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new GithubPublicationException(message);
        }
        return text;
    }

    private String nestedText(Map<?, ?> response, String parent, String key, String message) {
        Object nested = response == null ? null : response.get(parent);
        return nested instanceof Map<?, ?> map ? text(map, key, message) : fail(message);
    }

    private String fail(String message) {
        throw new GithubPublicationException(message);
    }

    public record PublicationRequest(boolean approved, String publicationId, String repository,
            String owner, String repo, String baseBranch, String repairBranch, String commitMessage,
            String pullRequestTitle, String pullRequestBody) {
    }

    public record PublicationResult(String repairBranch, String commitSha, String pullRequestUrl) {
    }

    private record PullRequestResponse(String url) {
    }

    public static class GithubPublicationException extends RuntimeException {
        public GithubPublicationException(String message) {
            super(message);
        }

        public GithubPublicationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
