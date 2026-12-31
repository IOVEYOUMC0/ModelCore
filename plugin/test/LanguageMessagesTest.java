package lab.modelcore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class LanguageMessagesTest {
    @Test void replacesCraftEngineAndBraceArguments() {
        assertEquals("Hello Alex / Alex / 42", LanguageMessages.format(
            "Hello <arg:name> / {name} / <arg:count>", Map.of("name", "Alex", "count", 42)));
    }

    @Test void leavesMissingArgumentsVisibleForDiagnostics() {
        assertEquals("Missing <arg:id>", LanguageMessages.format("Missing <arg:id>", Map.of()));
    }

    @Test void onlyScalarMessagesAreExpectedByTheLoader() {
        assertThrows(NullPointerException.class, () -> LanguageMessages.format(null, Map.of()));
    }
}
