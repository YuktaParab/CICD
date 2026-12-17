package com.selfhealing.cicd.parser;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RegexExtractor {

    private static final Pattern CANNOT_FIND_MODULE = Pattern.compile(
            "Cannot find module\\s+['\"]?([^'\"\\r\\n]+)['\"]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern MODULE_NOT_FOUND = Pattern.compile(
            "(?:Module not found|Can't resolve)[:\\s]+['\"]?([^'\"\\r\\n]+)['\"]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern JS_SYNTAX = Pattern.compile(
            "(?:SyntaxError|Unexpected token|Unexpected identifier|Parsing error)", Pattern.CASE_INSENSITIVE);
    private static final Pattern JAVA_ERROR = Pattern.compile(
            "(?:^|\\s)([^\\s:]+\\.(?:java|kt)):(\\d+)(?::\\d+)?\\s*:\\s*(?:error|ERROR)\\s*(.*)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAVEN_JAVA_ERROR = Pattern.compile(
            "^\\s*(?:\\[ERROR\\]\\s+)?(.+?\\.(?:java|kt)):\\[(\\d+),\\d+\\]\\s+(.+)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAVEN_COMPILATION_MARKER = Pattern.compile(
            "\\b(?:compilation error|compilation failure|cannot find symbol)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MAVEN_DEPENDENCY_FAILURE = Pattern.compile(
            "\\b(?:could not resolve dependencies|could not find artifact|dependencyresolutionexception)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MAVEN_JUNIT_DEPENDENCY_FAILURE = Pattern.compile(
            "(?:package\\s+org\\.junit|import\\s+org\\.junit|JUnit\\s+dependency|junit[^\\r\\n]*not found)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NPM_FAILURE = Pattern.compile(
            "\\bnpm\\s+ERR!\\b|\\b(?:npm install|npm ci)\\b.*\\b(?:failed|error|unable)\\b|\\bERESOLVE\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TEST_FAILURE = Pattern.compile(
            "\\b(?:FAIL|failed tests?|test suites? failed|tests? failed|assertionerror|"
                    + "assertionfailederror|junit.*failure|jest.*failed|there are test failures)\\b"
                    + "|\\bFailures?:\\s*[1-9]\\d*\\b|\\bErrors?:\\s*[1-9]\\d*\\b"
                    + "|expected:.*\\bbut was:\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PORT_FAILURE = Pattern.compile(
            "\\bEADDRINUSE\\b|address already in use", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOCKER_FAILURE = Pattern.compile(
            "\\b(?:docker build|failed to solve|error response from daemon|dockerfile)\\b.*\\b(?:error|failed|failure)\\b|\\bfailed to solve:",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MISSING_SCRIPT = Pattern.compile(
            "npm\\s+ERR!\\s+Missing script:\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENVIRONMENT_FAILURE = Pattern.compile(
            "\\b(?:missing environment|environment variable|process\\.env\\.[A-Z0-9_]+)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONFIGURATION_FAILURE = Pattern.compile(
            "\\b(?:missing configuration|configuration variable|config(?:uration)?\\s+(?:key|value)|configuration is missing)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_AND_LINE = Pattern.compile(
            "(?:^|\\s)([^\\s:]+\\.(?:js|jsx|ts|tsx|java|kt|py)):(\\d+)(?::\\d+)?", Pattern.CASE_INSENSITIVE);

    private RegexExtractor() {
    }

    public static Extraction extract(String line) {
        Extraction missingScript = match(line, ErrorType.BUILD_COMMAND_ERROR, MISSING_SCRIPT,
                "Missing npm build script", 0.99);
        if (missingScript != null) {
            return missingScript.withModule(missingScript.matcher().group(1));
        }

        Extraction port = simple(line, ErrorType.PORT_ERROR, PORT_FAILURE, 0.99);
        if (port != null) {
            return port;
        }
        Extraction docker = simple(line, ErrorType.DOCKER_ERROR, DOCKER_FAILURE, 0.95);
        if (docker != null) {
            return docker;
        }
        Extraction module = match(line, ErrorType.DEPENDENCY_ERROR, CANNOT_FIND_MODULE, "Missing module", 0.98);
        if (module == null) {
            module = match(line, ErrorType.DEPENDENCY_ERROR, MODULE_NOT_FOUND, "Module not found", 0.97);
        }
        if (module != null) {
            return module.withModule(module.matcher().group(1).trim());
        }
        Extraction mavenDependency = simple(line, ErrorType.DEPENDENCY_ERROR,
                MAVEN_DEPENDENCY_FAILURE, 0.95);
        if (mavenDependency != null) {
            return mavenDependency;
        }
        Extraction junitDependency = simple(line, ErrorType.DEPENDENCY_ERROR,
                MAVEN_JUNIT_DEPENDENCY_FAILURE, 0.99);
        if (junitDependency != null) {
            return junitDependency;
        }
        Extraction mavenJava = match(line, ErrorType.COMPILATION_ERROR, MAVEN_JAVA_ERROR,
                "Java compilation error", 0.98);
        if (mavenJava != null) {
            return mavenJava.withFileAndLine(mavenJava.matcher().group(1).trim(),
                    Integer.valueOf(mavenJava.matcher().group(2)))
                    .withMessage(mavenJava.matcher().group(3).trim());
        }
        Extraction java = match(line, ErrorType.COMPILATION_ERROR, JAVA_ERROR, "Java compilation error", 0.98);
        if (java != null) {
            return java.withFileAndLine(java.matcher().group(1), Integer.valueOf(java.matcher().group(2)))
                    .withMessage(java.matcher().group(3).isBlank() ? "Java compilation error" : java.matcher().group(3).trim());
        }
        Extraction mavenCompilation = simple(line, ErrorType.COMPILATION_ERROR,
                MAVEN_COMPILATION_MARKER, 0.90);
        if (mavenCompilation != null) {
            return mavenCompilation;
        }
        Extraction javascript = simple(line, ErrorType.SYNTAX_ERROR, JS_SYNTAX, 0.96);
        if (javascript != null) {
            return javascript;
        }
        Extraction npm = simple(line, ErrorType.DEPENDENCY_ERROR, NPM_FAILURE, 0.91);
        if (npm != null) {
            return npm;
        }
        Extraction test = simple(line, ErrorType.TEST_FAILURE, TEST_FAILURE, 0.93);
        if (test != null) {
            return test;
        }
        Extraction configuration = simple(line, ErrorType.CONFIGURATION_ERROR, CONFIGURATION_FAILURE, 0.90);
        if (configuration != null) {
            return configuration;
        }
        return simple(line, ErrorType.ENVIRONMENT_ERROR, ENVIRONMENT_FAILURE, 0.90);
    }

    private static Extraction simple(String line, ErrorType type, Pattern pattern, double confidence) {
        return pattern.matcher(line).find() ? new Extraction(type, line.trim(), line.trim(), null, null, null, confidence, pattern.pattern(), null) : null;
    }

    private static Extraction match(String line, ErrorType type, Pattern pattern, String message, double confidence) {
        Matcher matcher = pattern.matcher(line);
        return matcher.find() ? new Extraction(type, message, line.trim(), null, null, null, confidence, pattern.pattern(), matcher) : null;
    }

    public record Extraction(
            ErrorType type,
            String message,
            String matchedLine,
            String filePath,
            Integer lineNumber,
            String moduleName,
            double confidence,
            String evidence,
            Matcher matcher) {

        Extraction withModule(String value) {
            return new Extraction(type, message, matchedLine, filePath, lineNumber, value, confidence, evidence, matcher);
        }

        Extraction withFileAndLine(String path, Integer line) {
            return new Extraction(type, message, matchedLine, path, line, moduleName, confidence, evidence, matcher);
        }

        Extraction withMessage(String value) {
            return new Extraction(type, value, matchedLine, filePath, lineNumber, moduleName, confidence, evidence, matcher);
        }
    }

    public static Extraction addFileContext(Extraction extraction, String line) {
        if (extraction == null || extraction.filePath() != null) {
            return extraction;
        }
        Matcher matcher = FILE_AND_LINE.matcher(line);
        return matcher.find() ? extraction.withFileAndLine(matcher.group(1), Integer.valueOf(matcher.group(2))) : extraction;
    }
}
