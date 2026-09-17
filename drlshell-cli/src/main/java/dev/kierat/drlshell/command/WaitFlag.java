package dev.kierat.drlshell.command;

import java.util.Optional;

import dev.kierat.drlshell.WaitValue;

/**
 * {@code M24 T-3}'s {@code d-flag}: strips a leading {@code --wait <value>} or a trailing one -
 * the last two tokens - from a command's raw argument string, the identical leading/trailing
 * symmetry {@link ForceFlag} already established for a bare flag, extended to one that takes a
 * value. Recognised in those two positions only, never scanned for anywhere in the remainder -
 * {@code CLAUDE.md}'s own {@code --session} note names exactly this discipline for a value-taking
 * flag: a value that merely contains the words must never be misread as the flag.
 */
final class WaitFlag {

    private static final String FLAG = "--wait";

    private WaitFlag() {
    }

    /**
     * {@code remaining} is {@code trimmedArguments} with the flag and its value removed;
     * {@code waitValue} is present exactly when the flag was found and its value parsed; {@code
     * error} is present exactly when the flag was found but its value could not be parsed - the
     * caller checks this first and returns without looking at {@code waitValue} or {@code
     * remaining}. Named {@code waitValue}, not {@code wait} - {@link Object#wait()} is final.
     */
    record Stripped(String remaining, Optional<WaitValue.Value> waitValue, Optional<String> error) {
    }

    static Stripped strip(String trimmedArguments) {
        if (trimmedArguments.equals(FLAG)) {
            return missingValue(trimmedArguments);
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
        }
        return new Stripped(trimmedArguments, Optional.empty(), Optional.empty());
    }

    private static Stripped missingValue(String original) {
        return new Stripped(original, Optional.empty(),
                Optional.of("'--wait' requires a value: a duration ('30s', '5m', '2h') or 'forever'"));
    }

    private static Stripped parsed(String token, String remaining, String original) {
        Optional<WaitValue.Value> value = WaitValue.parse(token);
        if (value.isEmpty()) {
            return new Stripped(original, Optional.empty(), Optional.of("'" + token
                    + "' is not a valid --wait value - expected a duration ('30s', '5m', '2h') or 'forever'"));
        }
        return new Stripped(remaining, value, Optional.empty());
    }
}
