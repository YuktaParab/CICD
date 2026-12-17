package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals("Missing field: summary.", exception.getMessage());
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

    @Test
    void parsesFencedJsonWithWindowsLineEndingsAndSurroundingWhitespace() {
        PatchProposalView result = parse("\r\n\r\n```json\r\n" + validJson("FIX_TEST", "src/App.java")
                + "\r\n```\r\n  ");

        assertEquals("src/App.java", result.filePath());
    }

    @Test
    void parsesUnlabelledCodeFence() {
        assertEquals("src/app.js", parse("```\n" + validJson("FIX_SYNTAX", "src/app.js") + "\n```").filePath());
    }

    @Test
    void rejectsNonJsonCodeFence() {
        assertRejected("```java\n" + validJson("FIX_SYNTAX", "src/app.js") + "\n```",
                "LLM response must use a JSON code fence.");
    }

    @Test
    void rejectsClassifierOutputWithClearMessage() {
        assertRejected("User Safety: safe", "LLM response is not a JSON object; it starts with: \"User Safety: safe\"");
    }

    @Test
    void doesNotExtractJsonFromSurroundingProse() {
        assertRejectedStartingWith("Here is the fix:\n```json\n" + validJson("FIX_SYNTAX", "src/app.js") + "\n```",
                "LLM response is not a JSON object; it starts with: \"Here is the fix: ```json");
    }

    @Test
    void rejectsTrailingContentAfterJsonObject() {
        assertRejected(validJson("FIX_SYNTAX", "src/app.js") + " Hope this helps!",
                "LLM response has unexpected content after the JSON object.");
        assertRejected(validJson("FIX_SYNTAX", "src/app.js") + "{\"filePath\":\"../secret\"}",
                "LLM response has unexpected content after the JSON object.");
    }

    @Test
    void rejectsDuplicateFieldsInsteadOfUsingTheLastValue() {
        String duplicate = validJson("FIX_SYNTAX", "src/app.js")
                .replace("\"filePath\":\"src/app.js\",", "\"filePath\":\"src/app.js\",\"filePath\":\"other.js\",");

        assertRejected(duplicate, "LLM response contains a duplicate field.");
    }

    @Test
    void rejectsTruncatedJson() {
        String json = validJson("FIX_SYNTAX", "src/app.js");

        assertRejected(json.substring(0, json.length() - 25), "LLM response JSON is truncated.");
    }

    @Test
    void rejectsUnescapedControlCharactersInsideStrings() {
        String json = validJson("FIX_SYNTAX", "src/app.js").replace("\"content\"", "\"line one\nline two\"");

        assertRejectedStartingWith(json, "LLM response was not valid JSON: ");
    }

    @Test
    void rejectsEmptyResponses() {
        assertRejected("", "LLM response is empty.");
        assertRejected("  \r\n ", "LLM response is empty.");
        assertRejected("```json\n```", "LLM response is not a JSON object; it starts with: \"\"");
    }

    @Test
    void rejectsWrongFieldTypes() {
        assertRejected(validJson("FIX_SYNTAX", "src/app.js").replace("\"success\":true", "\"success\":\"true\""),
                "Invalid field success: expected a boolean but was string.");
        assertRejected(validJson("FIX_SYNTAX", "src/app.js").replace("\"filePath\":\"src/app.js\"", "\"filePath\":42"),
                "Invalid field filePath: expected a string but was number.");
        assertRejected(validJson("FIX_SYNTAX", "src/app.js")
                        .replace("\"replacementContent\":\"content\"", "\"replacementContent\":[\"content\"]"),
                "Invalid field replacementContent: expected a string but was array.");
        assertRejectedStartingWith("[" + validJson("FIX_SYNTAX", "src/app.js") + "]",
                "LLM response is not a JSON object; it starts with: \"[{");
    }

    @Test
    void rejectsEmptyOrBinaryPatchContent() {
        assertRejected(validJson("FIX_SYNTAX", "src/app.js").replace("\"replacementContent\":\"content\"",
                "\"replacementContent\":\"  \""), "Invalid field replacementContent: must not be empty.");
        assertRejected(validJson("FIX_SYNTAX", "src/app.js").replace("\"replacementContent\":\"content\"",
                "\"replacementContent\":\"bad\\u0000byte\""), "Replacement content must be text.");
    }

    @Test
    void rejectsMissingRequiredFieldsWithoutInventingThem() {
        for (String field : new String[] {"success", "strategy", "summary", "filePath", "replacementContent",
                "explanation"}) {
            String json = validJson("FIX_SYNTAX", "src/app.js").replaceFirst("\"" + field + "\":(true|\"[^\"]*\"),?", "")
                    .replace(",}", "}");
            assertRejected(json, "Missing field: " + field + ".");
        }
    }

    @Test
    void reportsExactlyWhatIsWrongWithFilePath() {
        String valid = validJson("FIX_TEST", "src/app.js");

        assertRejected(valid.replace("\"filePath\":\"src/app.js\"", "\"filePath\":null"),
                "Invalid field filePath: expected a string but was null.");
        assertRejected(valid.replace("\"filePath\":\"src/app.js\"", "\"filePath\":\"\""),
                "Invalid field filePath: must not be empty.");
        assertRejected(valid.replace("\"filePath\":\"src/app.js\",", ""), "Missing field: filePath.");
        assertRejected(valid.replace("\"filePath\":\"src/app.js\"", "\"filePath\":{\"path\":\"src/app.js\"}"),
                "Invalid field filePath: expected a string but was object.");
    }

    @Test
    void parsesActualProviderResponseWithInventedPathSoCallersCanRejectIt() {
        // Captured verbatim from liquid/lfm-2.5-2.6b:free when the stale backend prompted with
        // "Relevant file path: null" and no file content: the model invents a path.
        String actual = """
                ```json
                {
                  "success": true,
                  "strategy": "FIX_TEST",
                  "summary": "Fixed failing test in CalculatorTest by correcting the assertion",
                  "filePath": "com.selfhealing.fixture/CalculatorTest",
                  "replacementContent": "import static org.junit.Assert.*;\\n\\npublic class CalculatorTest {\\n    @Test\\n    public void testAddition() {\\n        Calculator calc = new Calculator();\\n        assertEquals(5, calc.add(2, 3));\\n    }\\n}",
                  "explanation": "The test was failing with 'Tests run: 1, Failures: 1' indicating a single test case was not passing."
                }
                ```
                """;

        PatchProposalView result = parse(actual);

        // Syntactically safe, so the parser accepts it; the orchestrator must refuse it because it does not
        // name the file identified by the build log (see SelfHealingOrchestrationServiceTest).
        assertEquals("com.selfhealing.fixture/CalculatorTest", result.filePath());
    }

    private void assertRejected(String response, String expectedMessage) {
        PatchParser.PatchValidationException exception = assertThrows(PatchParser.PatchValidationException.class,
                () -> parser.parse(response), response);
        assertEquals(expectedMessage, exception.getMessage());
    }

    private void assertRejectedStartingWith(String response, String expectedPrefix) {
        PatchParser.PatchValidationException exception = assertThrows(PatchParser.PatchValidationException.class,
                () -> parser.parse(response), response);
        assertTrue(exception.getMessage().startsWith(expectedPrefix), exception.getMessage());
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
