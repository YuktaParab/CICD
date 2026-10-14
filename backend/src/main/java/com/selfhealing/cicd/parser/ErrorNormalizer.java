package com.selfhealing.cicd.parser;

public final class ErrorNormalizer {

    private ErrorNormalizer() {
    }

    public static ParsedError normalize(RegexExtractor.Extraction extraction, String stage) {
        if (extraction == null) {
            return new ParsedError(ErrorType.UNKNOWN_ERROR, "No recognized error pattern found",
                    null, null, null, null, stage, 0.20, "no recognized pattern");
        }
        return new ParsedError(extraction.type(), extraction.message(), extraction.matchedLine(),
                extraction.filePath(), extraction.lineNumber(), extraction.moduleName(), stage,
                extraction.confidence(), extraction.evidence());
    }
}
