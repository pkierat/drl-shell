package dev.kierat.drlshell;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Shell-side state: a name→value map with a fixed default per name, owned by {@link Shell}
 * and deliberately outside everything {@code replaceRuleBase()}/{@code resetSession()}
 * touch - that placement, not a guard inside either method, is the whole of "a setting
 * survives {@code /reset}, a global does not".
 *
 * <p><b>A typed value per name, not one parser for all of them.</b> Built with only
 * {@code table.max-width} (an integer), {@code set} originally parsed every value as an
 * {@code int} - correct for one setting, wrong the moment a second of a different shape
 * arrived. {@code package} (a string - any value is valid, there is nothing to validate) and
 * {@code fire.stack-trace} (a boolean) are that second and third setting; {@link ValueType}
 * is the smallest thing that lets three settings share one {@link #set} method without three
 * copies of its surrounding plumbing (name lookup, default-vs-current bookkeeping).
 *
 * <p>Carries its own default literal for {@code table.max-width} rather than reading {@code
 * TextRenderer.DEFAULT_TABLE_WIDTH}, even though the two name the same number today: this
 * core layer deliberately does not depend on anything under {@code
 * dev.kierat.drlshell.render}.
 */
final class Settings {

    static final String TABLE_MAX_WIDTH = "table.max-width";
    static final String PACKAGE = "package";
    static final String STACK_TRACE = "fire.stack-trace";

    private static final String DEFAULT_TABLE_MAX_WIDTH = "80";
    /**
     * Post-M8 review S12: {@code 0} and every negative value used to be accepted - {@code
     * TextRenderer.truncate}'s own budget check ({@code tableWidth - ELLIPSIS.length()}) just
     * happened not to crash on either, so a typo silently disabled truncation entirely rather
     * than being refused. Ten leaves room for the three-character ellipsis plus a handful of
     * real characters - a floor, not a claim about what looks good.
     */
    private static final int MIN_TABLE_MAX_WIDTH = 10;
    /** The documented default - distinct from {@code "shell"}, this project's internal package name. */
    private static final String DEFAULT_PACKAGE = "rules";
    private static final String DEFAULT_STACK_TRACE = "false";

    private enum ValueType { INT, STRING, BOOLEAN }

    private final Map<String, ValueType> types = new LinkedHashMap<>();
    private final Map<String, String> defaults = new LinkedHashMap<>();
    private final Map<String, String> values = new LinkedHashMap<>();

    Settings() {
        register(TABLE_MAX_WIDTH, ValueType.INT, DEFAULT_TABLE_MAX_WIDTH);
        register(PACKAGE, ValueType.STRING, DEFAULT_PACKAGE);
        register(STACK_TRACE, ValueType.BOOLEAN, DEFAULT_STACK_TRACE);
    }

    private void register(String name, ValueType type, String defaultValue) {
        types.put(name, type);
        defaults.put(name, defaultValue);
        values.put(name, defaultValue);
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

    /** The package `/save` writes, taken from this setting when changed, the documented default otherwise. */
    String packageName() {
        return values.get(PACKAGE);
    }

    /** Whether `/fire`'s own failure report includes the thrown exception's stack trace. */
    boolean stackTraceOnRequest() {
        return Boolean.parseBoolean(values.get(STACK_TRACE));
    }

    /**
     * The startup seam {@code DrlShell.call()} uses once, after {@code resolveTableWidth}
     * reads the real terminal - bypasses validation, since the caller is trusted and nothing
     * was typed for {@code /set}'s own {@code Outcome} plumbing to report.
     */
    void primeTableMaxWidth(int width) {
        values.put(TABLE_MAX_WIDTH, Integer.toString(width));
    }

    /**
     * Validates and applies, per {@code name}'s own {@link ValueType}. Returns empty on
     * success, or an error message when {@code rawValue} does not parse as that type - the
     * caller is responsible for checking {@link #has} first; {@code name} is assumed known
     * here. {@code STRING} never fails: any value, including one that merely looks like a
     * number, is a legitimate package name.
     */
    Optional<String> set(String name, String rawValue) {
        String stripped = rawValue.strip();
        return switch (types.get(name)) {
            case INT -> {
                try {
                    int parsed = Integer.parseInt(stripped);
                    if (name.equals(TABLE_MAX_WIDTH) && parsed < MIN_TABLE_MAX_WIDTH) {
                        yield Optional.of("'" + rawValue + "' must be at least " + MIN_TABLE_MAX_WIDTH);
                    }
                    values.put(name, Integer.toString(parsed));
                    yield Optional.empty();
                } catch (NumberFormatException e) {
                    yield Optional.of("'" + rawValue + "' is not a whole number");
                }
            }
            case BOOLEAN -> {
                String lower = stripped.toLowerCase(Locale.ROOT);
                if (lower.equals("true") || lower.equals("false")) {
                    values.put(name, lower);
                    yield Optional.empty();
                }
                yield Optional.of("'" + rawValue + "' is not 'true' or 'false'");
            }
            case STRING -> {
                values.put(name, stripped);
                yield Optional.empty();
            }
        };
    }
}
