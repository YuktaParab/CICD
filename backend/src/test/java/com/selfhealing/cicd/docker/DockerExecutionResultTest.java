package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DockerExecutionResultTest {

    @Test
    void representsSuccess() {
        DockerExecutionResult result = new DockerExecutionResult(true, 0, true, true, true,
                "ok", "", null, 12, null);

        assertTrue(result.success());
        assertEquals(0, result.exitCode());
    }

    @Test
    void representsFailureStage() {
        DockerExecutionResult result = DockerExecutionResult.failure("TIMEOUT", "timed out", 20);

        assertEquals("TIMEOUT", result.failureStage());
        assertEquals("timed out", result.failureReason());
    }
}
