package dev.kierat.drlshell.command;

import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.WaitValue;
import dev.kierat.drlshell.spi.WaitDeadline;

/**
 * {@code M24 T-3}'s {@code d-forever}/{@code d-flag}: resolves one command's effective wait -
 * an explicit {@code --wait}, the standing {@code /set wait} default, or the interactive/script
 * default - into either a refusal or a bound applied around the command's own engine calls,
 * through {@link WaitDeadline}. The plumbing every command that can wait shares, the identical
 * role {@link Confirmations} already plays for the standing {@code ask} policy.
 *
 * <p><b>Defaults, read off {@code confirmationsDisabled} alone - the same predicate {@code
 * d-forever}'s refusal itself reads, never a second script-mode flag</b> ({@code CLAUDE.md}'s
 * own warning against exactly that): when neither {@code --wait} nor {@code /set wait} says
 * anything, an interactive command's default is {@link WaitValue.Forever} and a script's default
 * is "no override at all" - {@link Optional#empty()}, which leaves whatever bound the connector
 * already had (today's {@code FALLBACK_PARK_TIMEOUT}/{@code DEFAULT_PARK_TIMEOUT}) untouched.
 * This is what makes the refusal never fire on an implicit default: a script's own default is
 * never {@code forever} in the first place.
 *
 * <p>{@code "forever"} is represented on the wire as a very large, finite {@link Duration}
 * ({@link #FOREVER}) rather than as the absence of a bound - {@code Park}'s own timeout loop is
 * unchanged by this milestone, and a decade is indistinguishable from unbounded to anyone who
 * would ever be waiting for it; only {@code Ctrl-C} is expected to end it.
 *
 * <p><b>The asymmetry is shown, not only true</b> ({@code Shell.announceWaiting}, a no-op
 * wherever {@code DrlShell.runInteractive} never wired a real {@link
 * dev.kierat.drlshell.WaitAnnouncer} in - a script, or startup composition):
 * whenever {@link #applying} is about to run a command's body with a deadline actually ambient,
 * it names that bound and names Ctrl-C first. Printed once, around the outer, synchronous body
 * of a command's own {@code execute} - not repeated by {@link Confirmations}'s own, independent
 * deadline re-application around a deferred commit, since a "yes" typed later is a different
 * top-level line the author already sees a fresh prompt for.
 */
record Waits(Supplier<String> waitSetting, BooleanSupplier confirmationsDisabled, Consumer<String> announce) {

    /** {@code d-forever}: represents "forever" as a bound long enough that only Ctrl-C ends it. */
    private static final Duration FOREVER = Duration.ofDays(3650);

    static Waits of(Shell shell) {
        return new Waits(shell::waitSetting, shell::confirmationsDisabled, shell::announceWaiting);
    }

    sealed interface Resolution permits Refused, Bound {
    }

    record Refused(String reason) implements Resolution {
    }

    /** {@code deadline} empty means "no override" - the script default with nothing standing. */
    record Bound(Optional<Duration> deadline) implements Resolution {
    }

    Resolution resolve(Optional<WaitValue.Value> explicit) {
        Optional<WaitValue.Value> effective = explicit.isPresent() ? explicit : standingOrContextDefault();
        if (effective.isPresent() && effective.get() instanceof WaitValue.Forever && confirmationsDisabled.getAsBoolean()) {
            return new Refused("--wait forever is refused - nobody is present to interrupt an unbounded wait here");
        }
        Optional<Duration> deadline = effective.map(value -> switch (value) {
            case WaitValue.Bounded(Duration duration) -> duration;
            case WaitValue.Forever ignored -> FOREVER;
        });
        return new Bound(deadline);
    }

    /**
     * Runs {@code work} with {@code deadline} ambient for its duration (nothing changes when
     * {@code deadline} is empty - the script default's own "no override"). Safe to nest: {@link
     * Confirmations#maybeAsk} wraps a mutating command's deferred commit with this same shape
     * independently, so a command that also applies it around its own synchronous body merely
     * re-sets the identical value redundantly - {@link WaitDeadline#clear()} is idempotent.
     */
    Outcome applying(Optional<Duration> deadline, Supplier<Outcome> work) {
        if (deadline.isEmpty()) {
            return work.get();
        }
        announce.accept(announcement(deadline.get()));
        WaitDeadline.set(deadline.get());
        try {
            return work.get();
        } finally {
            WaitDeadline.clear();
        }
    }

    private static String announcement(Duration deadline) {
        return deadline.equals(FOREVER)
                ? "waiting… (Ctrl-C to stop)"
                : "waiting up to " + humanize(deadline) + "… (Ctrl-C to stop)";
    }

    /**
     * The inverse of {@link WaitValue#parse}, for every value it can actually produce - each of
     * which is an exact multiple of one unit, since that is the only shape a duration reaches
     * this class in (an author's own {@code --wait 5m}, or {@code Settings}' identically-parsed
     * standing value). Never needs a fallback shape for a duration that is not a whole multiple
     * of one unit, because nothing in this codebase ever constructs one.
     */
    private static String humanize(Duration deadline) {
        long millis = deadline.toMillis();
        if (millis % 3_600_000 == 0) {
            return (millis / 3_600_000) + "h";
        }
        if (millis % 60_000 == 0) {
            return (millis / 60_000) + "m";
        }
        if (millis % 1_000 == 0) {
            return (millis / 1_000) + "s";
        }
        return millis + "ms";
    }

    private Optional<WaitValue.Value> standingOrContextDefault() {
        String raw = waitSetting.get();
        if (raw != null && !raw.isBlank()) {
            // Already validated at /set time (Settings.set refuses anything WaitValue.parse
            // cannot read) - a value stored there that fails to parse here would mean Settings
            // accepted something it should not have, not a case this method needs to handle.
            return WaitValue.parse(raw);
        }
        return confirmationsDisabled.getAsBoolean() ? Optional.empty() : Optional.of(new WaitValue.Forever());
    }
}
