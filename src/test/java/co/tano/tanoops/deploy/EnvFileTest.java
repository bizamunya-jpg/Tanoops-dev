package co.tano.tanoops.deploy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.model.Ports;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * .env.example parsing, missing values, and the written .env.
 */
class EnvFileTest {

    static final Environment TEST = new Environment("test", "develop", "test.demo.io", "api.test.demo.io",
            Ports.defaultFor("test"));
    static final AppConfig APP = new AppConfig("demo", "tano/demo", "/health", List.of(TEST));

    private static final String EXAMPLE = """
            # Database
            DATABASE_URL=postgres://user:pass@db:5432/app
            export SECRET_KEY="change me"
            DEBUG=false # true locally
            QUOTED='a b'
            APP_NAME=ignored
            not a line
            =nothing

            EMPTY=
            """;

    @Test
    void parsesExampleFiles() {
        Map<String, String> values = EnvFile.parse(EXAMPLE);
        assertEquals(List.of("DATABASE_URL", "SECRET_KEY", "DEBUG", "QUOTED", "APP_NAME", "EMPTY"),
                List.copyOf(values.keySet()));
        assertEquals("postgres://user:pass@db:5432/app", values.get("DATABASE_URL"));
        assertEquals("change me", values.get("SECRET_KEY"));
        assertEquals("false", values.get("DEBUG"));
        assertEquals("a b", values.get("QUOTED"));
        assertEquals("", values.get("EMPTY"));
    }

    @Test
    void namesLeaveOutTanoOpsVariables() {
        assertEquals(List.of("DATABASE_URL", "SECRET_KEY", "DEBUG", "QUOTED", "EMPTY"), EnvFile.names(EXAMPLE));
    }

    @Test
    void missingMeansAbsentOrBlank() {
        assertEquals(List.of("B", "C"), EnvFile.missing(List.of("A", "B", "C"), Map.of("A", "1", "B", "  ")));
    }

    @Test
    void renderAddsTanoOpsValuesAndTheyWin() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("SECRET_KEY", "s3cr3t");
        values.put("APP_NAME", "someone-else");
        String text = EnvFile.render(APP, TEST, values);
        Map<String, String> back = EnvFile.parse(text);
        assertEquals("s3cr3t", back.get("SECRET_KEY"));
        assertEquals("demo", back.get("APP_NAME"));
        assertEquals("test", back.get("APP_ENV"));
        assertEquals("test.demo.io", back.get("APP_DOMAIN"));
        assertEquals("api.test.demo.io", back.get("API_DOMAIN"));
        assertEquals("3200", back.get("FRONTEND_PORT"));
        assertEquals("8200", back.get("BACKEND_PORT"));
        assertEquals("demo-test", back.get("COMPOSE_PROJECT_NAME"));
        assertEquals(1, text.lines().filter(l -> l.startsWith("APP_NAME=")).count());
    }

    @Test
    void valuesSurviveTheRoundTrip() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("PLAIN", "abc-123_./:@,+=%");
        values.put("SPACES", "two words # not a comment");
        values.put("DOLLAR", "pa$$word");
        values.put("QUOTE", "it's \"quoted\" \\ $HOME");
        values.put("PEM", "-----BEGIN KEY-----\nabc\n-----END KEY-----");
        values.put("EMPTY", "");
        Map<String, String> back = EnvFile.parse(EnvFile.render(APP, TEST, values));
        values.forEach((k, v) -> assertEquals(v, back.get(k), k));
    }

    @Test
    void encodingFollowsComposeRules() {
        assertEquals("abc", EnvFile.encode("abc"));
        assertEquals("'two words'", EnvFile.encode("two words"));
        assertEquals("'pa$$word'", EnvFile.encode("pa$$word"), "single quotes: no interpolation");
        assertEquals("\"it's \\$HOME\"", EnvFile.encode("it's $HOME"));
        assertEquals("\"a\\nb\"", EnvFile.encode("a\r\nb"));
        assertThrows(IllegalArgumentException.class, () -> EnvFile.encode("a\0b"));
    }

    @Test
    void refusesBadNames() {
        assertThrows(IllegalArgumentException.class, () -> EnvFile.render(APP, TEST, Map.of("BAD NAME", "x")));
        assertThrows(IllegalArgumentException.class, () -> EnvFile.render(APP, TEST, Map.of("X;rm", "x")));
    }

    @Test
    void formNamesKeepExtraValues() {
        List<String> names = EnvFile.formNames("A=\nB=\n", Map.of("C", "3", "APP_ENV", "x"));
        assertEquals(List.of("A", "B", "C"), names);
        assertFalse(names.contains("APP_ENV"));
        assertTrue(EnvFile.RESERVED.contains("COMPOSE_PROJECT_NAME"));
    }
}
