package dev.kierat.drlshell.command;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code M18}'s {@code d-requires}: turns a {@link ShellCommand}'s own declarations -
 * {@link ShellCommand#requires()} and {@link ShellCommand#needsLocalContent()} - into one of
 * three answers against a particular engine and a particular session's local-content standing.
 * Pure and stateless, so the gate {@code Shell.execute} applies above dispatch (T-3) and the
 * classification tests (T-2) both read it the same way, and so it is testable with no {@link
 * dev.kierat.drlshell.Shell} at all - {@code Primitive}-level unavailability needs
 * no rule base, no snippet store, nothing but a command's own declarations and an {@link Engine}.
 *
 * <p>{@link ShellCommand#needsLocalContent()} is checked first: a command declaring both would be
 * a defect ({@code CommandCapabilityDeclarationsTest} already asserts no registered command
 * does), but if one ever did, "this needs content no attachment carries" is the more specific,
 * more actionable of the two refusals.
 */
public final class CommandAvailability {

    private CommandAvailability() {
    }

    /** What {@link #evaluate} answers. */
    public sealed interface Result {
        /** Every declaration this command made is satisfied - it runs normally. */
        record Available() implements Result {}

        /** {@link ShellCommand#needsLocalContent()} was {@code true} and this session has none. */
        record NeedsLocalContent() implements Result {}

        /**
         * {@link ShellCommand#reducedWithoutLocalContent()} was {@code true} and this session has
         * none - {@code US-43}'s third state ({@code T-5}). The command still runs; it is the
         * command's own {@link ShellCommand#execute} that decides how to degrade, reading local
         * content's own availability itself. This gate only marks the fact of it.
         */
        record Reduced() implements Result {}

        /** At least one {@link Primitive} in {@link ShellCommand#requires()} is not supported. */
        record UnsupportedPrimitives(Set<Primitive> missing) implements Result {
            public UnsupportedPrimitives {
                missing = Set.copyOf(missing);
            }
        }
    }

    public static Result evaluate(ShellCommand command, Engine engine, boolean hasLocalContent) {
        if (!hasLocalContent && command.needsLocalContent()) {
            return new Result.NeedsLocalContent();
        }
        Set<Primitive> missing = new LinkedHashSet<>();
        for (Primitive primitive : command.requires()) {
            if (!engine.supports(primitive)) {
                missing.add(primitive);
            }
        }
        if (!missing.isEmpty()) {
            return new Result.UnsupportedPrimitives(missing);
        }
        return !hasLocalContent && command.reducedWithoutLocalContent() ? new Result.Reduced() : new Result.Available();
    }

    /**
     * {@code d-mode} (T-8, M18): the primitives a read-only attachment's own {@link Engine}
     * declines - {@link Engine}'s own class Javadoc names exactly these seven as "Writes, every
     * one of them optional and gated," plus {@link Primitive#FIRE_AGENDA_GROUP}, {@link
     * Primitive#FIRE}'s own sibling. Never derived from a command's {@link ShellCommand#requires()}
     * - a command can declare a mix of read and write primitives, and only the write ones are
     * mode's own business.
     *
     * <p><b>Public since {@code US-57}:</b> this set is also the answer to "is this command a
     * mutation?", which is what decides whether the standing {@code ask} policy has anything to
     * say about it. Deliberately the same set for both questions - a second enumeration of "what
     * writes" is the stale-table shape this codebase has been bitten by before, and the two
     * questions have never disagreed about a primitive.
     */
    public static final Set<Primitive> WRITE_PRIMITIVES = Set.of(Primitive.INSERT, Primitive.UPDATE,
            Primitive.DELETE, Primitive.FIRE, Primitive.FIRE_AGENDA_GROUP, Primitive.INSTALL,
            Primitive.REMOVE, Primitive.SET_GLOBAL);

    /**
     * What a session carries about its own attachment's mode - empty/empty for a local session,
     * which is what keeps every existing {@link #reasonFor(Result)} caller's wording unchanged
     * ({@code T-8}'s own "no user-visible change" requirement).
     */
    public record ModeContext(Connector.@Nullable Mode mode, Set<Connector.Mode> connectorModes) {
        public static final ModeContext NONE = new ModeContext(null, Set.of());
    }

    /** {@link #reasonFor(Result, ModeContext)} with {@link ModeContext#NONE} - every T-3/T-4/T-5 call site. */
    public static Optional<String> reasonFor(Result result) {
        return reasonFor(result, ModeContext.NONE);
    }

    /**
     * The one place {@code result}'s reason is worded, so {@code Shell}'s own dispatch gate and
     * {@code /help}'s marking can never say two different things about the same refusal.
     *
     * <p>{@code d-mode}'s three-way wording for {@link Result.UnsupportedPrimitives}, applied
     * only when <em>every</em> missing primitive is write-shaped and the attachment is read-only
     * - a mix of read and write primitives missing together falls back to the plain listing,
     * since naming "reconnect in read-write" would be only half true.
     */
    public static Optional<String> reasonFor(Result result, ModeContext modeContext) {
        if (result instanceof Result.UnsupportedPrimitives(var missing)
                && modeContext.mode() == Connector.Mode.READ_ONLY
                && !missing.isEmpty() && WRITE_PRIMITIVES.containsAll(missing)) {
            return Optional.of(modeContext.connectorModes().contains(Connector.Mode.READ_WRITE)
                    ? "this attachment is read-only - reconnect with --mode read-write to allow it"
                    : "this attachment is read-only, and read-write is not a mode this connector "
                            + "offers at all");
        }
        return switch (result) {
            case Result.Available ignored -> Optional.empty();
            case Result.NeedsLocalContent ignored -> Optional.of(
                    "it needs content only a session this shell built has (its own rule base, "
                            + "snippets, or classpath)");
            case Result.Reduced ignored -> Optional.of(
                    "some of what it does is filtered by the shell instead of the engine, under "
                            + "different rules - no joins, no eval, no bound variables, and its "
                            + "own coercion");
            case Result.UnsupportedPrimitives(var missing) -> Optional.of("the engine does not support "
                    + missing.stream().map(p -> p.name().toLowerCase(Locale.ROOT))
                            .collect(Collectors.joining(", ")));
        };
    }
}
