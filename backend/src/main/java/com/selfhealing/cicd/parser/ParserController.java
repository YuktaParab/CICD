package com.selfhealing.cicd.parser;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/parser")
public class ParserController {

    private final LogParser logParser = new LogParser();

    @PostMapping("/analyze")
    public ParsedError analyze(@RequestBody AnalyzeRequest request) {
        return logParser.parse(request == null ? null : request.log());
    }

    public record AnalyzeRequest(String log) {
    }
}
