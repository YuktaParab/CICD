package com.selfhealing.cicd.github.model;

import com.fasterxml.jackson.annotation.JsonProperty;

public record GithubRepository(
        String name,
        GithubOwner owner,
        @JsonProperty("default_branch") String defaultBranch,
        @JsonProperty("html_url") String url,
        boolean fork,
        @JsonProperty("private") boolean privateRepository) {

    public record GithubOwner(String login) {
    }
}
