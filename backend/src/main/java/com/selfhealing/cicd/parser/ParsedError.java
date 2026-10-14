package com.selfhealing.cicd.parser;

public record ParsedError(
        ErrorType errorType,
        String message,
        String matchedLine,
        String filePath,
        Integer lineNumber,
        String moduleName,
        String stage,
        double confidence,
        String evidence) {
}
