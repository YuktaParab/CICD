package com.selfhealing.cicd.github.controller;

import java.util.Map;

import com.selfhealing.cicd.github.service.GithubService.GithubAuthenticationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;

@RestControllerAdvice
public class GithubExceptionHandler {

    @ExceptionHandler(GithubAuthenticationException.class)
    ResponseEntity<Map<String, String>> authenticationFailure(GithubAuthenticationException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(RestClientResponseException.class)
    ResponseEntity<Map<String, String>> githubFailure(RestClientResponseException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("error", "GitHub API request failed. Please try again."));
    }
}
