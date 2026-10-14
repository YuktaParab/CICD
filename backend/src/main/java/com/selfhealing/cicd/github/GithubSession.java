package com.selfhealing.cicd.github;

public final class GithubSession {

    public static final String ACCESS_TOKEN_ATTRIBUTE = GithubSession.class.getName() + ".accessToken";
    public static final String OAUTH_STATE_ATTRIBUTE = GithubSession.class.getName() + ".oauthState";

    private GithubSession() {
    }
}
