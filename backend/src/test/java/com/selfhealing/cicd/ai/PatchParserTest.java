package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.selfhealing.cicd.rca.RepairStrategy;
import org.junit.jupiter.api.Test;

class PatchParserTest {

    private final PatchParser parser = new PatchParser();

    @Test
    void parsesValidJson() {
        PatchProposalView result = parse("""
                {"success":true,"strategy":"FIX_SYNTAX","summary":"Fix syntax","filePath":"src/app.js",
                "replacementContent":"const value = 1;","explanation":"Corrected syntax"}
                """);

        assertEquals("FIX_SYNTAX", result.strategy().name());
        assertEquals("src/app.js", result.filePath());
    }

    @Test
    void parsesJsonWrappedInJsonCodeFence() {
        PatchProposalView result = parse("""
                ```json
                {"success":true,"strategy":"FIX_SYNTAX","summary":"Fix syntax","filePath":"src/app.js",
                "replacementContent":"const value = 1;","explanation":"Corrected syntax"}
                ```
                """);

        assertEquals("FIX_SYNTAX", result.strategy().name());
        assertEquals("src/app.js", result.filePath());
    }

    @Test
    void rejectsMalformedJson() {
        assertThrows(PatchParser.PatchValidationException.class, () -> parser.parse("{"));
    }

    @Test
    void rejectsMissingFields() {
        PatchParser.PatchValidationException exception = assertThrows(PatchParser.PatchValidationException.class,
                () -> parser.parse("{\"success\":true,\"strategy\":\"FIX_SYNTAX\"}"));
        assertEquals("Missing or invalid field: summary", exception.getMessage());
    }

    @Test
    void rejectsInvalidStrategy() {
        assertThrows(PatchParser.PatchValidationException.class,
                () -> parser.parse(validJson("NOT_A_STRATEGY", "src/app.js")));
    }

    @Test
    void rejectsUnsafePaths() {
        for (String path : new String[] {"../../secret.txt", "C:\\Users\\test\\file.txt", "/etc/passwd",
                ".git/config", ".env", ".env.production", "server.key", "private.pem", "id_rsa"}) {
            assertThrows(PatchParser.PatchValidationException.class,
                    () -> parser.parse(validJson("FIX_SYNTAX", path)), path);
        }
    }

    private PatchProposalView parse(String json) {
        var proposal = parser.parse(json);
        return new PatchProposalView(proposal.strategy(), proposal.filePath());
    }

    private String validJson(String strategy, String path) {
        return "{\"success\":true,\"strategy\":\"" + strategy + "\",\"summary\":\"summary\","
                + "\"filePath\":\"" + path.replace("\\", "\\\\") + "\","
                + "\"replacementContent\":\"content\",\"explanation\":\"explanation\"}";
    }

    private record PatchProposalView(RepairStrategy strategy, String filePath) {
    }
}
