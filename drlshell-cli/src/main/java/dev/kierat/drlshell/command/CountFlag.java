package dev.kierat.drlshell.command;

import org.jspecify.annotations.Nullable;

/**
 * A flag that takes a positive count of facts - {@code --limit <n>}, {@code --max-facts <n>} -
 * stripped from a leading or a trailing position of a command's raw argument string, the same two
 * positions {@link WaitFlag} recognises, and never scanned for anywhere else in the remainder.
 */
final class CountFlag {

    static final CountFlag LIMIT = new CountFlag("--limit", "20");
    static final CountFlag MAX_FACTS = new CountFlag("--max-facts", "5000");

    private final String flag;
    private final String expected;

    private CountFlag(String flag, String example) {
        this.flag = flag;
        this.expected = "a positive whole number of facts, such as '" + flag + " " + example + "'";
    }

    /**
     * {@code remaining} is {@code trimmedArguments} with the flag and its value removed; {@code count}
     * is present exactly when the flag was found with a positive count; {@code error} is present
     * exactly when the flag was found without one - the caller checks it first.
     */
    record Stripped(String remaining, @Nullable Integer count, @Nullable String error) {
    }

    Stripped strip(String trimmedArguments) {
        if (trimmedArguments.equals(flag)) {
            return missingValue(trimmedArguments);
        }
        if (trimmedArguments.startsWith(flag + " ")) {
            String afterFlag = trimmedArguments.substring(flag.length()).stripLeading();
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
            if (maybeFlag.equals(flag)) {
                String remaining = headLastSpace < 0 ? "" : head.substring(0, headLastSpace).stripTrailing();
                return parsed(lastToken, remaining, trimmedArguments);
            }
            if (lastToken.equals(flag)) {
                return missingValue(trimmedArguments);
            }
        }
        return new Stripped(trimmedArguments, null, null);
    }

    private Stripped missingValue(String original) {
        return new Stripped(original, null, "'" + flag + "' requires a value: " + expected);
    }

    private Stripped parsed(String token, String remaining, String original) {
        int count;
        try {
            count = Integer.parseInt(token);
        } catch (NumberFormatException e) {
            count = 0;
        }
        if (count < 1) {
            return new Stripped(original, null, "'" + token + "' is not a valid " + flag + " value - expected "
                    + expected);
        }
        return new Stripped(remaining, count, null);
    }
}
