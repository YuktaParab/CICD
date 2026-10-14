package com.selfhealing.cicd.rca;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.LogParser;
import com.selfhealing.cicd.parser.ParsedError;
import org.junit.jupiter.api.Test;

class RootCauseEngineTest {

    private final LogParser parser = new LogParser();
    private final RootCauseEngine engine = new RootCauseEngine();

    @Test
    void classifiesMissingNpmDependency() {
        RootCause result = analyze("npm run build\nError: Cannot find module 'react'");

        assertMapping(result, ErrorType.DEPENDENCY_ERROR, "Missing dependency", RepairStrategy.ADD_DEPENDENCY);
    }

    @Test
    void classifiesJavaScriptSyntaxError() {
        RootCause result = analyze("tsc\nSyntaxError: Unexpected token }");

        assertMapping(result, ErrorType.SYNTAX_ERROR, "Invalid source syntax", RepairStrategy.FIX_SYNTAX);
    }

    @Test
    void classifiesJavaCompilationError() {
        RootCause result = analyze("mvn compile\nsrc/Main.java:18:9: error: ';' expected");

        assertMapping(result, ErrorType.COMPILATION_ERROR, "Source compilation failure",
                RepairStrategy.FIX_COMPILATION);
    }

    @Test
    void classifiesTestFailure() {
        RootCause result = analyze("npm test\nFAIL src/app.test.js");

        assertMapping(result, ErrorType.TEST_FAILURE, "Failing test or assertion", RepairStrategy.FIX_TEST);
    }

    @Test
    void classifiesPortConflict() {
        RootCause result = analyze("npm start\nError: listen EADDRINUSE: address already in use");

        assertMapping(result, ErrorType.PORT_ERROR, "Port conflict", RepairStrategy.FIX_PORT);
    }

    @Test
    void classifiesDockerFailure() {
        RootCause result = analyze("docker build -t app .\nfailed to solve: process did not complete");

        assertMapping(result, ErrorType.DOCKER_ERROR, "Dockerfile or container build problem",
                RepairStrategy.FIX_DOCKERFILE);
    }

    @Test
    void classifiesMissingNpmBuildScript() {
        RootCause result = analyze("npm run build\nnpm ERR! Missing script: \"build\"");

        assertMapping(result, ErrorType.BUILD_COMMAND_ERROR, "Missing or invalid build command",
                RepairStrategy.FIX_BUILD_COMMAND);
    }

    @Test
    void classifiesUnknownErrorWithoutAutomaticRepair() {
        RootCause result = analyze("runner started\nsome informational output");

        assertMapping(result, ErrorType.UNKNOWN_ERROR, "UNKNOWN", RepairStrategy.NO_AUTOMATIC_REPAIR);
    }

    @Test
    void confidenceIsBoundedAndStrongerEvidenceDoesNotReduceScore() {
        ParsedError weak = new ParsedError(ErrorType.DEPENDENCY_ERROR, "Missing module",
                "Cannot find module", null, null, null, "START", 0.9, "module pattern");
        ParsedError strong = parser.parse("npm run build\nError: Cannot find module 'react'");

        double weakScore = engine.analyze(weak).confidence();
        double strongScore = engine.analyze(strong).confidence();

        assertTrue(weakScore >= 0.0 && weakScore <= 1.0);
        assertTrue(strongScore >= 0.0 && strongScore <= 1.0);
        assertTrue(strongScore >= weakScore);
    }

    private RootCause analyze(String log) {
        return engine.analyze(parser.parse(log));
    }

    private void assertMapping(RootCause result, ErrorType errorType, String rootCause,
            RepairStrategy repairStrategy) {
        assertEquals(errorType, result.errorType());
        assertEquals(rootCause, result.rootCause());
        assertEquals(repairStrategy, result.repairStrategy());
        assertTrue(result.confidence() >= 0.0 && result.confidence() <= 1.0);
        assertTrue(result.evidence().size() >= 1);
    }
}
