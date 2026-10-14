package com.selfhealing.cicd.rca;

import com.selfhealing.cicd.parser.ParsedError;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rca")
public class RootCauseController {

    private final RootCauseEngine rootCauseEngine = new RootCauseEngine();

    @PostMapping("/analyze")
    public RootCause analyze(@RequestBody ParsedError parsedError) {
        return rootCauseEngine.analyze(parsedError);
    }
}
