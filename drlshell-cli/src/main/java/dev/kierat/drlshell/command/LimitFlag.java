package dev.kierat.drlshell.command;

import org.jspecify.annotations.Nullable;

/**
 * Strips a leading {@code --limit <n>} or a trailing one from a command's raw argument string, in
 * the same two positions {@link WaitFlag} recognises, and never scanned for anywhere else in the
 * remainder.
 */
final class LimitFlag {

    private static final String FLAG = "--limit";
    private static final String EXPECTED = "a positive whole number of facts, such as '--limit 20'";

    private LimitFlag() {
    }

    /**
     * {@code remaining} is {@code trimmedArguments} with the flag and its value removed; {@code limit}
     * is present exactly when the flag was found with a positive count; {@code error} is present
     * exactly when the flag was found without one - the caller checks it first.
     */
    record Stripped(String remaining, @Nullable Integer limit, @Nullable String error) {
    }

    static Stripped strip(String trimmedArguments) {
        if (trimmedArguments.equals(FLAG)) {
            return new Stripped(trimmedArguments, null, "'" + FLAG + "' requires a value: " + EXPECTED);
        }
        if (trimmedArguments.startsWith(FLAG + " ")) {
            String afterFlag = trimmedArguments.substring(FLAG.length()).stripLeading();
            int space = afterFlag.indexOf(' ');
            String token = space < 0 ? afterFlag : afterFlag.substring(0, space);
            String remaining = space < 0 ? "" : afterFlag.substring(space + 1).stripLeading();
            return parsed(token, remaining, trimmedArguments);
        }
        int lastSpace = trimmedArguments.lastIndexOf(' ');
        if (lastSpace >= 0) {
            String head = trimmedArguments.substring(0, lastSpace);
            String lastToken = trimmedArguments.substring(lastSpace + 1);
            int headLastSpace = head.lastIndexOf(' ');
            String maybeFlag = headLastSpace < 0 ? head : head.substring(headLastSpace + 1);
            if (maybeFlag.equals(FLAG)) {
                String remaining = headLastSpace < 0 ? "" : head.substring(0, headLastSpace).stripTrailing();
                return parsed(lastToken, remaining, trimmedArguments);
            }
            if (lastToken.equals(FLAG)) {
                return new Stripped(trimmedArguments, null, "'" + FLAG + "' requires a value: " + EXPECTED);
            }
        }
        return new Stripped(trimmedArguments, null, null);
    }

    private static Stripped parsed(String token, String remaining, String original) {
        int limit;
        try {
            limit = Integer.parseInt(token);
        } catch (NumberFormatException e) {
            limit = 0;
        }
        if (limit < 1) {
            return new Stripped(original, null, "'" + token + "' is not a valid --limit value - expected " + EXPECTED);
        }
        return new Stripped(remaining, limit, null);
    }
}
