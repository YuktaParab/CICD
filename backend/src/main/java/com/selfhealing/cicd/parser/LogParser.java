package com.selfhealing.cicd.parser;

public final class LogParser {

    public ParsedError parse(String rawLog) {
        if (rawLog == null || rawLog.isBlank()) {
            return ErrorNormalizer.normalize(null, LogStateMachine.State.START.name());
        }

        LogStateMachine stateMachine = new LogStateMachine();
        RegexExtractor.Extraction extraction = null;
        for (String line : rawLog.split("\\R", -1)) {
            stateMachine.processLine(line);
            RegexExtractor.Extraction candidate = RegexExtractor.extract(line);
            if (candidate != null && (extraction == null
                    || candidate.confidence() > extraction.confidence())) {
                extraction = RegexExtractor.addFileContext(candidate, line);
            }
        }
        return ErrorNormalizer.normalize(extraction, stateMachine.getStage());
    }
}
