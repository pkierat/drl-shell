package dev.kierat.drlshell.command;

import java.util.Locale;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.OperationBoundary;

/**
 * {@code M24 T-6} of {@code docs/tasks/M24/waiting-and-watching.adoc}: strips a leading
 * {@code --after=<op>} or {@code --before=<op>} - {@code =}-separated, unlike {@code --wait}'s
 * own space-separated value, matching the plan's own literal examples ({@code --after=fire},
 * {@code /facts --before=fire Order}). Leading position only: every example in the plan and in
 * the stories has it first, with the command's own ordinary argument (a type name, a pattern)
 * following.
 */
final class BoundaryFlag {

    private static final String AFTER_PREFIX = "--after=";
    private static final String BEFORE_PREFIX = "--before=";

    private BoundaryFlag() {
    }

    record Stripped(String remaining, @Nullable OperationBoundary boundary, @Nullable String error) {
    }

    static Stripped strip(String trimmedArguments) {
        if (trimmedArguments.startsWith(AFTER_PREFIX)) {
            return parsed(trimmedArguments, AFTER_PREFIX, OperationBoundary.Phase.AFTER);
        }
        if (trimmedArguments.startsWith(BEFORE_PREFIX)) {
            return parsed(trimmedArguments, BEFORE_PREFIX, OperationBoundary.Phase.BEFORE);
        }
        return new Stripped(trimmedArguments, null, null);
    }

    private static Stripped parsed(String trimmedArguments, String prefix, OperationBoundary.Phase phase) {
        String afterPrefix = trimmedArguments.substring(prefix.length());
        int space = afterPrefix.indexOf(' ');
        String token = space < 0 ? afterPrefix : afterPrefix.substring(0, space);
        String remaining = space < 0 ? "" : afterPrefix.substring(space + 1).stripLeading();
        if (token.isEmpty()) {
            return new Stripped(trimmedArguments, null, "'" + prefix + "' requires an operation type");
        }
        OperationBoundary.OperationType type = parseType(token).orElse(null);
        if (type == null) {
            return new Stripped(trimmedArguments, null, "'" + token
                    + "' is not a recognised operation - expected fire, insert, update, delete or set-global");
        }
        return new Stripped(remaining, new OperationBoundary(type, phase), null);
    }

    private static Optional<OperationBoundary.OperationType> parseType(String token) {
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "fire" -> Optional.of(OperationBoundary.OperationType.FIRE);
            case "insert" -> Optional.of(OperationBoundary.OperationType.INSERT);
            case "update" -> Optional.of(OperationBoundary.OperationType.UPDATE);
            case "delete" -> Optional.of(OperationBoundary.OperationType.DELETE);
            case "set-global", "setglobal", "set_global" -> Optional.of(OperationBoundary.OperationType.SET_GLOBAL);
            default -> Optional.empty();
        };
    }

    /** The text an author would type back for {@code boundary} - used in every message about one. */
    static String describe(OperationBoundary boundary) {
        String flag = boundary.phase() == OperationBoundary.Phase.BEFORE ? "--before=" : "--after=";
        return flag + describeType(boundary.type());
    }

    /**
     * The text an author would type back for {@code type} alone, the half {@link #describe}
     * appends after its flag - {@link OptionValues#operationTypeNames()} reads this rather than
     * restating the rendering rule, so completion can never offer a spelling {@link #parseType}
     * would then refuse.
     */
    static String describeType(OperationBoundary.OperationType type) {
        return type.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
