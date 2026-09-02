package dev.kierat.drlshell;

import java.util.function.Supplier;

import dev.kierat.drlshell.render.OutcomeRenderer;
import dev.kierat.drlshell.render.TextRenderer;

/**
 * {@code --format}: which of the two {@code Outcome} renderings a driver uses. {@code TEXT} is
 * every mode's default, so every pre-existing {@code InteractiveDriver}/{@code ScriptDriver}
 * constructor call, in production and in tests, keeps meaning exactly what it always meant.
 */
enum OutputFormat {
    TEXT,
    JSON;

    /**
     * The {@link OutcomeRenderer} this format selects - the one place the choice is made, where
     * {@code InteractiveDriver}, {@code ScriptDriver} and {@code DrlShell} each used to make
     * it again in their own {@code if (format == JSON)} branch.
     *
     * <p>{@code textOptions} is a supplier, called per render rather than once here, so a
     * {@code /set table.max-width} typed mid-session reaches the very next rendered line. The
     * JSON renderer ignores it entirely: it carries no colour and is never suppressed by
     * {@code --quiet}.
     */
    OutcomeRenderer renderer(Supplier<TextRenderer.Options> textOptions) {
        return switch (this) {
            case TEXT -> OutcomeRenderer.text(textOptions);
            case JSON -> OutcomeRenderer.json();
        };
    }
}
