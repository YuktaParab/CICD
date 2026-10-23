package com.selfhealing.cicd.parser;

import java.util.Locale;

public final class LogStateMachine {

    public enum State {
        START, INSTALLING, COMPILING, TESTING, BUILDING, DOCKERIZING, FAILED, SUCCESS
    }

    private State state = State.START;
    private State lastStage = State.START;

    public void processLine(String line) {
        String value = line == null ? "" : line.toLowerCase(Locale.ROOT);
        if (value.contains("docker build") || value.contains("dockerfile") || value.contains("buildkit")) {
            transition(State.DOCKERIZING);
        } else if (value.contains("npm install") || value.contains("npm ci") || value.contains("yarn install")
                || value.contains("installing dependencies")) {
            transition(State.INSTALLING);
        } else if (value.contains("npm test") || value.contains("jest") || value.contains("junit")
                || value.matches(".*\\btest(s|ing)?\\b.*")) {
            transition(State.TESTING);
        } else if (value.contains("tsc") || value.contains("javac") || value.contains("compile")
                || value.contains("compiling")) {
            transition(State.COMPILING);
        } else if (!value.contains("build failure")
                && (value.contains("npm run build") || value.matches(".*\\bbuild(ing)?\\b.*"))) {
            transition(State.BUILDING);
        }

        if (value.matches(".*\\b(error|fail|failed|failure|exception)\\b.*") || value.contains("npm err!")
                || value.contains("eaddrinuse")) {
            state = State.FAILED;
        } else if (value.contains("build successful") || value.contains("build succeeded")
                || value.contains("process completed successfully") || value.matches(".*\\bsuccess\\b.*")) {
            state = State.SUCCESS;
        }
    }

    public State getState() {
        return state;
    }

    public String getStage() {
        return lastStage == State.START ? State.START.name() : lastStage.name();
    }

    private void transition(State next) {
        if (next != State.FAILED && next != State.SUCCESS) {
            lastStage = next;
        }
        state = next;
    }
}
