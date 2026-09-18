package dev.kierat.drlshell.command;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-1} of {@code docs/tasks/M25/completing-options.adoc}, {@code d-source}: the only
 * source of a command's options is what it already publishes for {@code /help} - no {@code
 * Set<String> options()} on {@link ShellCommand}, since a second description of the same fact is
 * the defect shape {@code scope()}, {@code requires()} and {@code needsLocalContent()} were each
 * introduced to avoid. {@code d-guard}, the registry-enumerating table this extraction is checked
 * against, lives in {@code CommandOptionsTest}, not here.
 */
public final class CommandOptions {

    private static final Pattern OPTION = Pattern.compile("--[a-zA-Z][a-zA-Z-]*");

    /** {@code d-available}: the only three options that need {@code Primitive.AWAIT} to be honoured. */
    private static final Map<String, Primitive> REQUIRES = Map.of(
            "--wait", Primitive.AWAIT,
            "--after", Primitive.AWAIT,
            "--before", Primitive.AWAIT);

    private CommandOptions() {
    }

    /** Every {@code --<name>} option {@code command} accepts, read from its own {@link ShellCommand#syntax()}. */
    public static Set<String> of(ShellCommand command) {
        Set<String> options = new LinkedHashSet<>();
        Matcher matcher = OPTION.matcher(command.syntax());
        while (matcher.find()) {
            options.add(matcher.group());
        }
        return options;
    }

    /** The {@link Primitive} the addressed session must support for {@code option} to be honourable, if any. */
    public static Optional<Primitive> primitiveFor(String option) {
        return Optional.ofNullable(REQUIRES.get(option));
    }
}
