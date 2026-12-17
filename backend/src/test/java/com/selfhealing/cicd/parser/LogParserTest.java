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
    void parsesPastedJavacMissingSemicolonLogForCodeJava() {
        ParsedError result = parser.parse("code.java:3: error: ';' expected");

        assertEquals(ErrorType.COMPILATION_ERROR, result.errorType());
        assertEquals("code.java", result.filePath());
        assertEquals(3, result.lineNumber());
        assertTrue(result.message().contains("';' expected"));
    }

    @Test
    void parsesMavenCannotFindSymbolCompilationError() {
        ParsedError result = parser.parse("""
                [INFO] --- maven-compiler-plugin:3.13.0:compile (default-compile) @ demo ---
                [ERROR] COMPILATION ERROR :
                [ERROR] /workspace/src/main/java/com/example/App.java:[18,9] cannot find symbol
                [ERROR]   symbol:   variable missingValue
                [ERROR] -> [Help 1]
                [ERROR] BUILD FAILURE
                """);

        assertEquals(ErrorType.COMPILATION_ERROR, result.errorType());
        assertEquals("/workspace/src/main/java/com/example/App.java", result.filePath());
        assertEquals(18, result.lineNumber());
        assertTrue(result.message().contains("cannot find symbol"));
        assertEquals("COMPILING", result.stage());
    }

    @Test
    void parsesMavenJUnitFailureSummary() {
        ParsedError result = parser.parse("""
                [INFO] --- maven-surefire-plugin:3.5.3:test (default-test) @ demo ---
                [ERROR] Tests run: 1, Failures: 1, Errors: 0, Skipped: 0
                [ERROR] There are test failures.
                [ERROR] BUILD FAILURE
                """);

        assertEquals(ErrorType.TEST_FAILURE, result.errorType());
        assertEquals("TESTING", result.stage());
    }

    @Test
    void preservesUnknownForBareMavenBuildFailure() {
        ParsedError result = parser.parse("mvn test\n[ERROR] BUILD FAILURE");

        assertEquals(ErrorType.UNKNOWN_ERROR, result.errorType());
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
