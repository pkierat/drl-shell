package dev.kierat.drlshell.render;

import java.util.Optional;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;

/**
 * One rendering of an {@link Outcome}, chosen once per process by {@code --format} - the seam
 * that keeps {@code InteractiveDriver}, {@code ScriptDriver} and {@code DrlShell}'s own
 * startup reporting from each carrying their own {@code if (format == JSON)} branch. All three
 * did, and the three branches were not identical: two called {@link JsonRenderer}'s one-argument
 * form and one its two-argument form, and only the script one had a text-mode location prefix to
 * apply. Selecting a strategy up front puts each of those where the format that needs it lives,
 * so a third format is one new implementation rather than three new branches.
 *
 * <p><b>Nothing here holds a rendered {@code Options} value.</b> {@link #text} takes a supplier
 * and calls it per render, so {@code table.max-width} and {@code fire.stack-trace} are read
 * through on every line and a {@code /set} typed mid-session reaches the very next one - the same
 * "read through, never capture" discipline {@code D-22} established for {@code RuleBase} and
 * {@code US-11a} applied to these two settings.
 */
public interface OutcomeRenderer {

    /**
     * The text to print, or {@link Optional#empty()} when this outcome renders as nothing - a
     * confirmation suppressed by {@code --quiet}, say. Used where there is no source location to
     * carry: an interactive line, or a startup-option outcome.
     */
    Optional<String> render(Outcome outcome);

    /**
     * The same, for a unit read from a script or a pipe: {@code sourceName} is the file name or
     * {@code <stdin>}, and {@code line} the 1-indexed line the unit began on. Where that
     * location goes is the format's own business - a prefix on the text, a field on the object.
     */
    Optional<String> render(Outcome outcome, String sourceName, int line);

    /**
     * {@code --format text}. A failure carries a {@code source:line: } prefix in the located
     * form; a success does not, since it is printed on its own and there is nothing to locate.
     */
    static OutcomeRenderer text(Supplier<TextRenderer.Options> options) {
        return new OutcomeRenderer() {

            @Override
            public Optional<String> render(Outcome outcome) {
                return TextRenderer.render(outcome, options.get());
            }

            @Override
            public Optional<String> render(Outcome outcome, String sourceName, int line) {
                return render(outcome).map(text ->
                        outcome.isFailure() ? sourceName + ":" + line + ": " + text : text);
            }
        };
    }

    /**
     * {@code --format json}. Always present: one JSON object per line, deterministically, is what
     * a downstream consumer needs, and {@code --quiet} - a text-formatting nicety - has nothing
     * to say about it. The located form puts {@code source} and {@code line} in the object
     * itself; a text-style prefix would not be valid JSON.
     */
    static OutcomeRenderer json() {
        return new OutcomeRenderer() {

            @Override
            public Optional<String> render(Outcome outcome) {
                return Optional.of(JsonRenderer.render(outcome));
            }

            @Override
            public Optional<String> render(Outcome outcome, String sourceName, int line) {
                return Optional.of(JsonRenderer.render(outcome, sourceName, line));
            }
        };
    }
}
