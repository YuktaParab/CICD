package com.selfhealing.cicd.github.controller;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.nio.file.Path;
import java.util.Map;

import com.selfhealing.cicd.config.GithubProperties;
import com.selfhealing.cicd.github.GithubSession;
import com.selfhealing.cicd.github.model.GithubBranch;
import com.selfhealing.cicd.github.model.GithubConnectionStatus;
import com.selfhealing.cicd.github.model.GithubRepository;
import com.selfhealing.cicd.github.service.GithubService;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientResponseException;

@RestController
@RequestMapping("/api/github")
public class GithubController {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Logger LOGGER = LoggerFactory.getLogger(GithubController.class);

    private final GithubService githubService;
    private final com.selfhealing.cicd.github.service.GithubPublicationService publicationService;
    private final GithubProperties properties;
    private final Path workspaceRoot;

    public GithubController(GithubService githubService,
            com.selfhealing.cicd.github.service.GithubPublicationService publicationService,
            GithubProperties properties,
            @org.springframework.beans.factory.annotation.Value("${self-healing.workspace-root:}") String workspaceRoot) {
        this.githubService = githubService;
        this.publicationService = publicationService;
        this.properties = properties;
        this.workspaceRoot = workspaceRoot == null || workspaceRoot.isBlank() ? null : Path.of(workspaceRoot);
    }

    @GetMapping("/login")
    public ResponseEntity<?> login(HttpSession session) {
        LOGGER.info("GitHub OAuth login reached: clientIdPresent={}, clientSecretPresent={}, redirectUriPresent={}, frontendUrlPresent={}",
                hasText(properties.getClientId()), hasText(properties.getClientSecret()),
                hasText(properties.getRedirectUri()), hasText(properties.getFrontendUrl()));
        if (!githubService.isConfigured()) {
            LOGGER.warn("GitHub OAuth login rejected because backend configuration is incomplete; final redirect destination=HTTP 503 response");
            return ResponseEntity.status(503)
                    .body(new ErrorResponse("GitHub OAuth is not configured on the backend."));
        }
        String state = randomState();
        session.setAttribute(GithubSession.OAUTH_STATE_ATTRIBUTE, state);
        LOGGER.info("GitHub OAuth state generated: true; redirect URI={}", properties.getRedirectUri());
        try {
            URI authorizationUri = URI.create(githubService.buildLoginUrl(state));
            LOGGER.info("GitHub OAuth login final redirect destination: GitHub authorization endpoint");
            return ResponseEntity.status(302).location(authorizationUri).build();
        } catch (RuntimeException exception) {
            LOGGER.error("GitHub OAuth login failed: exceptionClass={}, message={}",
                    exception.getClass().getName(), sanitize(exception.getMessage()));
            throw exception;
        }
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(String code, String state, String error, HttpSession session) {
        String redirect = properties.getFrontendUrl();
        boolean validOAuthState = validState(state, session);
        LOGGER.info("GitHub OAuth callback reached: codePresent={}, providerErrorPresent={}, stateValid={}, redirect URI={}",
                code != null, error != null, validOAuthState, properties.getRedirectUri());
        if (error != null || code == null || !validOAuthState) {
            LOGGER.warn("GitHub OAuth callback rejected before token exchange: codePresent={}, providerErrorPresent={}, stateValid={}",
                    code != null, error != null, validOAuthState);
            redirect += "?githubError=GitHub%20authentication%20was%20cancelled%20or%20invalid.";
            return ResponseEntity.status(302).location(URI.create(redirect)).build();
        }
        try {
            githubService.authenticate(code, session);
            session.removeAttribute(GithubSession.OAUTH_STATE_ATTRIBUTE);
            LOGGER.info("GitHub OAuth callback completed successfully");
            return ResponseEntity.status(302).location(URI.create(redirect)).build();
        } catch (RestClientResponseException | GithubService.GithubApiException exception) {
            LOGGER.warn("GitHub OAuth callback failed during token exchange: {}", githubService.safeErrorMessage(exception));
            redirect += "?githubError=GitHub%20authentication%20failed.";
            return ResponseEntity.status(302).location(URI.create(redirect)).build();
        }
    }

    @GetMapping("/status")
    public GithubConnectionStatus status(HttpSession session) {
        return new GithubConnectionStatus(session.getAttribute(GithubSession.ACCESS_TOKEN_ATTRIBUTE) != null);
    }

    @GetMapping("/repos")
    public List<GithubRepository> repositories(HttpSession session) {
        return githubService.getRepositories(session);
    }

    @GetMapping("/repos/{owner}/{repo}/branches")
    public List<GithubBranch> branches(@PathVariable String owner, @PathVariable String repo,
            HttpSession session) {
        return githubService.getBranches(owner, repo, session);
    }

    @PostMapping("/repos/{owner}/{repo}/checkout")
    public GithubCheckoutResponse checkout(@PathVariable String owner, @PathVariable String repo,
            @RequestBody CheckoutRequest request, HttpSession session) {
        if (request == null || request.branch() == null || request.branch().isBlank()) {
            throw new GithubService.GithubCheckoutException("A repository branch is required.");
        }
        GithubService.CheckoutResult result = githubService.checkoutRepository(owner, repo,
                request.branch(), workspaceRoot, session);
        return new GithubCheckoutResponse(
                result.repository(), result.branch(), result.commitSha(), result.workingDirectory());
    }

    @PostMapping("/publish")
    public com.selfhealing.cicd.github.service.GithubPublicationService.PublicationResult publish(
            @RequestBody com.selfhealing.cicd.github.service.GithubPublicationService.PublicationRequest request,
            HttpSession session) {
        return publicationService.publish(request, session);
    }

    @ExceptionHandler(GithubService.GithubCheckoutException.class)
    ResponseEntity<Map<String, String>> checkoutFailure(GithubService.GithubCheckoutException exception) {
        return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(com.selfhealing.cicd.github.service.GithubPublicationService.GithubPublicationException.class)
    ResponseEntity<Map<String, String>> publicationFailure(
            com.selfhealing.cicd.github.service.GithubPublicationService.GithubPublicationException exception) {
        return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
    }

    private boolean validState(String state, HttpSession session) {
        Object expected = session.getAttribute(GithubSession.OAUTH_STATE_ATTRIBUTE);
        return expected instanceof String && expected.equals(state);
    }

    private static String randomState() {
        byte[] state = new byte[24];
        RANDOM.nextBytes(state);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(state);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "no error details returned";
        }
        return message.replaceAll("(?i)(client_secret|access_token|token|code|cookie|session)", "[REDACTED]");
    }

    private record ErrorResponse(String error) {
    }

    public record CheckoutRequest(String branch) {
    }

    public record GithubCheckoutResponse(String repository, String branch, String commitSha, Path workingDirectory) {
    }
}
