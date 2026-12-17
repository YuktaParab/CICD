package com.selfhealing.cicd.policy;

public record PolicyDecision(Status status, String reason) {

    public enum Status {
        ALLOWED,
        MANUAL_REVIEW,
        REJECTED
    }

    public boolean allowed() {
        return status == Status.ALLOWED;
    }
}
