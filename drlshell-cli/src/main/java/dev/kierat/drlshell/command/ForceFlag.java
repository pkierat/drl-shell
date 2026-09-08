package dev.kierat.drlshell.command;

/**
 * {@code US-56}'s {@code d-force}: strips a leading or trailing {@code --force} from a command's
 * raw argument string, in the two positions {@code /drop} and {@code /classpath remove} already
 * shipped - the one implementation {@code /delete} and {@code /update} gain rather than each
 * growing its own copy. Applied before any branch decides what kind of argument the remainder is,
 * so {@code --force} never ends up read as part of a pattern or a value.
 */
final class ForceFlag {

    private static final String FLAG = "--force";

    private ForceFlag() {
    }

    /** The argument text with {@code --force} removed, and whether it was present. */
    record Stripped(String remaining, boolean forced) {}

    static Stripped strip(String trimmedArguments) {
        if (trimmedArguments.equals(FLAG)) {
            return new Stripped("", true);
        }
        if (trimmedArguments.startsWith(FLAG + " ")) {
            return new Stripped(trimmedArguments.substring(FLAG.length()).stripLeading(), true);
        }
        if (trimmedArguments.endsWith(" " + FLAG)) {
            return new Stripped(
                    trimmedArguments.substring(0, trimmedArguments.length() - FLAG.length()).stripTrailing(), true);
        }
        return new Stripped(trimmedArguments, false);
    }
}
