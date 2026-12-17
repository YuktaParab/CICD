package com.selfhealing.cicd.github.model;

public record GithubBranch(String name, Commit commit) {
    public GithubBranch(String name) {
        this(name, null);
    }

    public record Commit(String sha) {
    }
}
