package com.selfhealing.cicd.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LogStateMachineTest {

    @Test
    void followsRepresentativeCiPipelineAndFailsInTestStage() {
        LogStateMachine machine = new LogStateMachine();

        machine.processLine("npm ci");
        assertEquals(LogStateMachine.State.INSTALLING, machine.getState());
        machine.processLine("mvn compile");
        assertEquals(LogStateMachine.State.COMPILING, machine.getState());
        machine.processLine("npm test");
        assertEquals(LogStateMachine.State.TESTING, machine.getState());
        machine.processLine("FAIL src/app.test.js");

        assertEquals(LogStateMachine.State.FAILED, machine.getState());
        assertEquals("TESTING", machine.getStage());
    }

    @Test
    void recognizesDockerBuildAndSuccess() {
        LogStateMachine machine = new LogStateMachine();

        machine.processLine("docker build -t app .");
        assertEquals(LogStateMachine.State.DOCKERIZING, machine.getState());
        machine.processLine("build successful");

        assertEquals(LogStateMachine.State.SUCCESS, machine.getState());
        assertEquals("BUILDING", machine.getStage());
    }
}
