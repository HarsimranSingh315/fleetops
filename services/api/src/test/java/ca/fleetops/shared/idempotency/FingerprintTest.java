package ca.fleetops.shared.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/**
 * FND-11 follow-up (review of PR #76), CR-14: the fingerprint is taken over a canonical body. The same
 * request with its fields in another order must replay, not get a false 422; a real change must not.
 * Expected results written by hand.
 */
class FingerprintTest {

    private final IdempotentCommands commands = new IdempotentCommands(null, null, JsonMapper.builder().build());

    record Invite(String email, List<String> roles) {
    }

    private String of(Object body) {
        return commands.fingerprint(body, Map.of());
    }

    private static Map<String, Object> ordered(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    @Test
    void CR14_fieldOrderDoesNotChangeTheFingerprint() {
        assertThat(of(ordered("a", 1, "b", "two"))).isEqualTo(of(ordered("b", "two", "a", 1)));
    }

    @Test
    void CR14_nestedFieldOrderDoesNotChangeTheFingerprint() {
        Object one = ordered("load", ordered("stops", List.of(ordered("city", "Calgary", "seq", 1), ordered("city", "Red Deer", "seq", 2)),
                "currency", "CAD"), "note", "x");
        Object two = ordered("note", "x", "load", ordered("currency", "CAD",
                "stops", List.of(ordered("seq", 1, "city", "Calgary"), ordered("seq", 2, "city", "Red Deer"))));
        assertThat(of(one)).isEqualTo(of(two));
    }

    @Test
    void CR14_aTypedRequestAndTheSameMapAgree() {
        assertThat(of(new Invite("a@example.test", List.of("dispatcher"))))
                .isEqualTo(of(ordered("roles", List.of("dispatcher"), "email", "a@example.test")));
    }

    @Test
    void CR14_realChangesStillChangeTheFingerprint() {
        String base = of(ordered("a", 1, "b", List.of("x", "y")));
        assertThat(of(ordered("a", 2, "b", List.of("x", "y")))).as("a value").isNotEqualTo(base);
        assertThat(of(ordered("a", 1, "b", List.of("y", "x")))).as("array order counts").isNotEqualTo(base);
        assertThat(of(ordered("a", 1, "b", List.of("x", "y"), "c", null))).as("an added field").isNotEqualTo(base);
        assertThat(of(ordered("a", "1", "b", List.of("x", "y")))).as("a number is not a string").isNotEqualTo(base);
    }

    @Test
    void CR14_pathParametersCountInAnyOrder() {
        Map<String, String> first = new LinkedHashMap<>();
        first.put("organization", "o");
        first.put("id", "1");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("id", "1");
        second.put("organization", "o");
        assertThat(commands.fingerprint(ordered("a", 1), first)).isEqualTo(commands.fingerprint(ordered("a", 1), second));
        second.put("id", "2");
        assertThat(commands.fingerprint(ordered("a", 1), first)).isNotEqualTo(commands.fingerprint(ordered("a", 1), second));
    }
}
