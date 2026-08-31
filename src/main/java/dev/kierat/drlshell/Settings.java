package dev.kierat.drlshell;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code D-18}'s shell-side state (US-11a): a name→value map with a fixed default per name,
 * owned by {@link Shell} and deliberately outside everything {@code replaceRuleBase()}/
 * {@code resetSession()} touch — that placement, not a guard inside either method, is the
 * whole of "a setting survives {@code /reset}, a global does not".
 *
 * <p>Carries its own default literal for {@code table.max-width} rather than reading {@code
 * TextRenderer.DEFAULT_TABLE_WIDTH}, even though the two name the same number today: {@code
 * D-7} keeps this core layer from depending on anything under {@code
 * dev.kierat.drlshell.render}.
 */
final class Settings {

    static final String TABLE_MAX_WIDTH = "table.max-width";
    private static final String DEFAULT_TABLE_MAX_WIDTH = "80";

    private final Map<String, String> defaults = new LinkedHashMap<>();
    private final Map<String, String> values = new LinkedHashMap<>();

    Settings() {
        defaults.put(TABLE_MAX_WIDTH, DEFAULT_TABLE_MAX_WIDTH);
        values.put(TABLE_MAX_WIDTH, DEFAULT_TABLE_MAX_WIDTH);
    }

    List<String> names() {
        return List.copyOf(defaults.keySet());
    }

    boolean has(String name) {
        return defaults.containsKey(name);
    }

    String valueOf(String name) {
        return values.get(name);
    }

    String defaultOf(String name) {
        return defaults.get(name);
    }

    int tableMaxWidth() {
        return Integer.parseInt(values.get(TABLE_MAX_WIDTH));
    }

    /**
     * The startup seam {@code DrlShell.call()} uses once, after {@code resolveTableWidth}
     * reads the real terminal — bypasses validation, since the caller is trusted and nothing
     * was typed for {@code /set}'s own {@code Outcome} plumbing to report.
     */
    void primeTableMaxWidth(int width) {
        values.put(TABLE_MAX_WIDTH, Integer.toString(width));
    }

    /**
     * Validates and applies. Returns empty on success, or an error message when {@code
     * rawValue} does not parse — the caller is responsible for checking {@link #has} first;
     * {@code name} is assumed known here.
     */
    Optional<String> set(String name, String rawValue) {
        try {
            int parsed = Integer.parseInt(rawValue.strip());
            values.put(name, Integer.toString(parsed));
            return Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.of("'" + rawValue + "' is not a whole number");
        }
    }
}
