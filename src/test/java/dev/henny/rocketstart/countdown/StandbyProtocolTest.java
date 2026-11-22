package dev.henny.rocketstart.countdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.List;
import org.junit.jupiter.api.Test;

class StandbyProtocolTest {
    @Test
    void parsesGoWithArgumentsAndMode() throws Exception {
        StandbyProtocol.Request request = StandbyProtocol.parse(
                "{\"token\":\"abc\",\"action\":\"go\",\"mode\":\"merge\",\"args\":[\"--username\",\"Steve\",\"\"]}");
        assertEquals("abc", request.token());
        assertEquals(StandbyProtocol.Action.GO, request.action());
        assertEquals(StandbyProtocol.Mode.MERGE, request.mode());
        assertEquals(List.of("--username", "Steve", ""), request.args());
    }

    @Test
    void defaultsToReplaceWithoutArguments() throws Exception {
        StandbyProtocol.Request request = StandbyProtocol.parse("{\"token\":\"abc\",\"action\":\"STATUS\"}");
        assertEquals(StandbyProtocol.Action.STATUS, request.action());
        assertEquals(StandbyProtocol.Mode.REPLACE, request.mode());
        assertTrue(request.args().isEmpty());
    }

    @Test
    void rejectsMalformedRequests() {
        assertCode("bad_request", "not json");
        assertCode("bad_request", "[1,2]");
        assertCode("bad_request", "{\"action\":\"go\"}");
        assertCode("bad_request", "{\"token\":1,\"action\":\"go\"}");
        assertCode("bad_request", "{\"token\":\"a\"}");
        assertCode("bad_request", "{\"token\":\"a\",\"action\":\"go\",\"args\":\"--demo\"}");
        assertCode("bad_request", "{\"token\":\"a\",\"action\":\"go\",\"args\":[1]}");
        assertCode("bad_request", "{\"token\":\"a\",\"action\":\"go\",\"mode\":\"append\"}");
        assertCode("unknown_action", "{\"token\":\"a\",\"action\":\"launch\"}");
    }

    @Test
    void neverPrintsTokenOrArguments() throws Exception {
        StandbyProtocol.Request request = StandbyProtocol.parse(
                "{\"token\":\"secret-token\",\"action\":\"go\",\"args\":[\"--accessToken\",\"secret-access\"]}");
        String text = request.toString();
        assertFalse(text.contains("secret"), text);
        assertTrue(text.contains("args=2"), text);
    }

    @Test
    void comparesTokens() {
        assertTrue(StandbyProtocol.tokenMatches("abc123", "abc123"));
        assertFalse(StandbyProtocol.tokenMatches("abc123", "abc124"));
        assertFalse(StandbyProtocol.tokenMatches("abc123", "abc1234"));
        assertFalse(StandbyProtocol.tokenMatches("abc123", ""));
        assertFalse(StandbyProtocol.tokenMatches("abc123", null));
        assertFalse(StandbyProtocol.tokenMatches(null, "abc123"));
    }

    @Test
    void createsLongRandomTokens() {
        SecureRandom random = new SecureRandom();
        String first = StandbyProtocol.newToken(random);
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]+"));
        assertNotEquals(first, StandbyProtocol.newToken(random));
    }

    private static void assertCode(String code, String line) {
        StandbyProtocol.ProtocolException error = assertThrows(StandbyProtocol.ProtocolException.class,
                () -> StandbyProtocol.parse(line), line);
        assertEquals(code, error.code(), line);
    }
}
