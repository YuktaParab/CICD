package com.selfhealing.cicd.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LogParserTest {

    private final LogParser parser = new LogParser();

    @Test
    void parsesMissingNpmDependency() {
        ParsedError result = parser.parse("npm run build\nError: Cannot find module 'react'");

        assertEquals(ErrorType.DEPENDENCY_ERROR, result.errorType());
        assertEquals("react", result.moduleName());
        assertEquals("BUILDING", result.stage());
    }

    @Test
    void parsesJavaScriptSyntaxError() {
        ParsedError result = parser.parse("tsc\n/path/src/app.ts:12\nSyntaxError: Unexpected token }");

        assertEquals(ErrorType.SYNTAX_ERROR, result.errorType());
        assertEquals("COMPILING", result.stage());
        assertTrue(result.matchedLine().contains("SyntaxError"));
    }

    @Test
    void parsesJavaCompilationError() {
        ParsedError result = parser.parse("mvn compile\nsrc/Main.java:18:9: error: ';' expected");

        assertEquals(ErrorType.COMPILATION_ERROR, result.errorType());
        assertEquals("src/Main.java", result.filePath());
        assertEquals(18, result.lineNumber());
        assertEquals("COMPILING", result.stage());
    }

    @Test
    void parsesTestFailure() {
        ParsedError result = parser.parse("npm test\nFAIL src/app.test.js");

        assertEquals(ErrorType.TEST_FAILURE, result.errorType());
        assertEquals("TESTING", result.stage());
    }

    @Test
    void parsesPortFailure() {
        ParsedError result = parser.parse("npm start\nError: listen EADDRINUSE: address already in use");

        assertEquals(ErrorType.PORT_ERROR, result.errorType());
        assertEquals("START", result.stage());
    }

    @Test
    void parsesDockerFailure() {
        ParsedError result = parser.parse("docker build -t app .\nfailed to solve: process \"/bin/sh\" did not complete");

        assertEquals(ErrorType.DOCKER_ERROR, result.errorType());
        assertEquals("DOCKERIZING", result.stage());
    }

    @Test
    void parsesMissingBuildScript() {
        ParsedError result = parser.parse("npm run build\nnpm ERR! Missing script: \"build\"");

        assertEquals(ErrorType.BUILD_COMMAND_ERROR, result.errorType());
        assertEquals("build", result.moduleName());
        assertEquals("BUILDING", result.stage());
    }

    @Test
    void returnsUnknownForUnrecognizedLog() {
        ParsedError result = parser.parse("runner started\nsome informational output");

        assertEquals(ErrorType.UNKNOWN_ERROR, result.errorType());
        assertEquals("START", result.stage());
    }
}
