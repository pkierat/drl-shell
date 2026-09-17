package dev.kierat.drlshell;

import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code M24 T-3}: the one text-to-value parser for {@code <duration|forever>}, shared by
 * {@code command.WaitFlag} (a per-command {@code --wait <value>}) and {@link Settings} (the
 * standing {@code /set wait <value>} default) - the identical reason {@code ConfirmationGate.
 * Policy} is parsed in one place rather than twice. A duration is a whole number followed by
 * {@code ms}, {@code s}, {@code m} or {@code h} - {@code "30s"}, {@code "5m"}, {@code "24h"} -
 * never ISO-8601, which is not what an author types at a prompt.
 */
public final class WaitValue {

    private static final Pattern DURATION = Pattern.compile("(\\d+)(ms|s|m|h)");

    private WaitValue() {
    }

    public sealed interface Value permits Bounded, Forever {
    }

    public record Bounded(Duration duration) implements Value {
    }

    public record Forever() implements Value {
    }

    /** Empty for anything that is neither a recognised duration nor {@code "forever"} (case-insensitive). */
    public static Optional<Value> parse(String token) {
        String stripped = token.strip();
        if (stripped.equalsIgnoreCase("forever")) {
            return Optional.of(new Forever());
        }
        Matcher matcher = DURATION.matcher(stripped);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        long amount = Long.parseLong(matcher.group(1));
        if (amount <= 0) {
            return Optional.empty();
        }
        Duration duration = switch (matcher.group(2)) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> throw new IllegalStateException("unreachable - the pattern only matches these four units");
        };
        return Optional.of(new Bounded(duration));
    }
}
