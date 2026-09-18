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
    /** {@code US-56}: the standing confirmation policy - a mutation on a session matching this is asked about. */
    static final String ASK = "ask";
    /** {@code M24 T-3}: the standing {@code --wait} default - a duration, {@code "forever"}, or unset. */
    static final String WAIT = "wait";

    private static final String DEFAULT_TABLE_MAX_WIDTH = "80";
    /**
     * Zero and every negative value used to be accepted: the truncation budget check just
     * happened not to crash on either, so a typo silently disabled truncation entirely rather
     * than being refused. Ten leaves room for the three-character ellipsis plus a handful of real
     * characters - a floor, not a claim about what looks good.
     */
    private static final int MIN_TABLE_MAX_WIDTH = 10;
    /** The documented default - distinct from {@code "shell"}, this project's internal package name. */
    private static final String DEFAULT_PACKAGE = "rules";
    private static final String DEFAULT_STACK_TRACE = "false";
    /**
     * {@code US-56}'s own default: no shell before {@code 1.2.0} could attach to anything, so a
     * local-only shell asks nothing extra under this value - the {@code M17} survival rule
     * ("a shell holding one local session behaves byte for byte as {@code 1.1.0} does").
     */
    private static final String DEFAULT_ASK = "remote";
    /**
     * {@code US-56}'s four recognised values, exposed package-wide so {@code DrlShell}'s own
     * {@code --ask} startup validation names exactly these - from this one source, never a second,
     * independently typed list.
     */
    static final List<String> ASK_VALUES = List.of("none", "local", "remote", "all");
    /**
     * {@code M24 T-3}: unset, stored as-is rather than run through {@link WaitValue#parse} -
     * {@link #set} never accepts it as an author-typed value, so it can only ever be this
     * registration's own default. {@code Waits} reads a blank value as "no standing override";
     * see its own class Javadoc for what that means interactively versus in a script.
     */
    private static final String DEFAULT_WAIT = "";

    /**
     * {@code M25 d-type}: package-private, not {@code private}, since {@code ShellCompleter}'s
     * own {@code /set} value completion (T-6) branches on this directly - a {@code switch} with
     * no {@code default} arm, so a sixth constant here is a compile-time obligation at that call
     * site too, the same discipline {@code JdiEngine}'s own dispatch over {@code Primitive}
     * already established.
     */
    enum ValueType { INT, STRING, BOOLEAN, ENUM, WAIT }

    private final Map<String, ValueType> types = new LinkedHashMap<>();
    private final Map<String, String> defaults = new LinkedHashMap<>();
    private final Map<String, String> values = new LinkedHashMap<>();
    private final Map<String, List<String>> enumValues = new LinkedHashMap<>();

    Settings() {
        register(TABLE_MAX_WIDTH, ValueType.INT, DEFAULT_TABLE_MAX_WIDTH);
        register(PACKAGE, ValueType.STRING, DEFAULT_PACKAGE);
        register(STACK_TRACE, ValueType.BOOLEAN, DEFAULT_STACK_TRACE);
        registerEnum(ASK, ASK_VALUES, DEFAULT_ASK);
        register(WAIT, ValueType.WAIT, DEFAULT_WAIT);
    }

    private void register(String name, ValueType type, String defaultValue) {
        types.put(name, type);
        defaults.put(name, defaultValue);
        values.put(name, defaultValue);
    }

    private void registerEnum(String name, List<String> allowed, String defaultValue) {
        register(name, ValueType.ENUM, defaultValue);
        enumValues.put(name, List.copyOf(allowed));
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

    /** {@code M25 T-6}: the declared type of {@code name}, for {@code ShellCompleter}'s own value completion. */
    ValueType typeOf(String name) {
        return types.get(name);
    }

    /**
     * {@code M25 T-6}, {@code d-type}: {@code name}'s own allowed values - {@code name} must be
     * {@link ValueType#ENUM}, the same precondition {@link #has} already extends to every other
     * accessor here. {@code ShellCompleter} never holds a second copy of this list ({@code
     * Settings.ASK_VALUES} has no completer-side twin).
     */
    List<String> enumValuesOf(String name) {
        return enumValues.get(name);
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

    /** {@code US-56}'s standing confirmation policy - one of {@link #ASK_VALUES}, never anything else. */
    String askPolicy() {
        return values.get(ASK);
    }

    /**
     * {@code M24 T-3}'s standing {@code --wait} default - a duration, {@code "forever"}, or
     * blank when nothing was ever set. {@code Waits} is the one reader; nothing else parses it.
     */
    String waitSetting() {
        return values.get(WAIT);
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
            case ENUM -> {
                String lower = stripped.toLowerCase(Locale.ROOT);
                List<String> allowed = enumValues.get(name);
                if (allowed.contains(lower)) {
                    values.put(name, lower);
                    yield Optional.empty();
                }
                yield Optional.of("'" + rawValue + "' is not one of: " + String.join(", ", allowed));
            }
            case WAIT -> {
                if (WaitValue.parse(stripped).isEmpty()) {
                    yield Optional.of("'" + rawValue
                            + "' is not a valid wait value - expected a duration ('30s', '5m', '2h') or 'forever'");
                }
                values.put(name, stripped.toLowerCase(Locale.ROOT));
                yield Optional.empty();
            }
        };
    }
}
