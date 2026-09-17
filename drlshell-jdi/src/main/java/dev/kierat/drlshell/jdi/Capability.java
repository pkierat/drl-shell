package dev.kierat.drlshell.jdi;

import java.util.EnumSet;
import java.util.Set;

import dev.kierat.drlshell.spi.Primitive;

/**
 * {@code T-8} / {@code d-capability}: {@code declared ∩ possible}, computed here as a pure
 * function of three inputs - never a set hardcoded in {@link JdiEngine} itself, and never a
 * single "primitive exists" check that would let a connector's own over-declaration leak
 * through. {@code declared} is the connector's own business ({@code Connector}, not this module,
 * decides it - this class only ever intersects it); {@code possible} is this machinery's own
 * upper bound for one attachment, narrowed by {@link Mode} (read-only removes every write) and
 * by {@code threadSafe} (false means {@code opCounter} is not maintained, so nothing needing a
 * quiescent instant is offered).
 *
 * <p><b>{@code possible} carries the six writes this machinery implements, and only in
 * read-write.</b> {@code T-9}'s own spike measured mutating invocation at a park safe (fifty
 * rounds of construct-insert-fire, 51.02 ms mean hold) and {@code T-10} shipped {@code insert},
 * {@code update}, {@code delete}, {@code setGlobal}, {@code fire} and {@code fireAgendaGroup} on
 * {@link JdiEngine} - but this set was left empty in that milestone, so {@code supports} denied
 * every one of them in both modes. Nothing noticed until {@code US-59} shipped a connector and
 * something finally asked. {@code INSTALL} and {@code REMOVE} stay out because they were never
 * implemented at all: a primitive belongs here when the machinery can perform it, never when it
 * merely has a method for it.
 *
 * <p><b>Public, not package-private</b> - found by {@code T-11} while building a real,
 * external-package connector against this module's own public surface: {@link JdiEngine}'s
 * public constructor already took a {@link Mode}, but a package-private {@code Capability} made
 * that constructor uncallable from any connector outside this package. Composition, proved
 * rather than assumed, is what caught it.
 */
public final class Capability {

    private static final Set<Primitive> READS = EnumSet.of(
            Primitive.DESCRIBE, Primitive.TYPES, Primitive.FACTS, Primitive.FACT,
            Primitive.RULES, Primitive.QUERIES, Primitive.GLOBALS, Primitive.PENDING_ACTIVATIONS,
            // M24 T-5: awaiting a boundary observes, it does not mutate - a read-only attachment
            // offers it exactly as it offers every other read, per US-59's own scenario ("a
            // read-only attachment offers no write at all"). Whatever action list a watch block
            // runs inside the window is still gated by that action's own write primitive.
            Primitive.AWAIT);

    /**
     * Exactly what {@link JdiEngine} can actually perform against a target - {@code M20}'s own
     * {@code T-10}, each pinned by its own IT against a real JVM. Adding a name here is a
     * deliberate widening of this machinery's upper bound, never a consequence of implementing a
     * method: {@code INSTALL} and {@code REMOVE} are absent because no implementation exists.
     */
    private static final Set<Primitive> WRITES_IMPLEMENTED = EnumSet.of(
            Primitive.INSERT, Primitive.UPDATE, Primitive.DELETE,
            Primitive.SET_GLOBAL, Primitive.FIRE, Primitive.FIRE_AGENDA_GROUP);

    private Capability() {
    }

    /** {@code d-capability}: read-only or read-write, chosen when the connection is made. */
    public enum Mode { READ_ONLY, READ_WRITE }

    /**
     * This machinery's own upper bound for one attachment - never widened by what a connector
     * declares, only ever narrowed further by {@code declared} in {@link #supports}.
     */
    static Set<Primitive> possible(Mode mode, boolean threadSafe) {
        if (!threadSafe) {
            return EnumSet.noneOf(Primitive.class);
        }
        Set<Primitive> possible = EnumSet.copyOf(READS);
        if (mode == Mode.READ_WRITE) {
            possible.addAll(WRITES_IMPLEMENTED);
        }
        return possible;
    }

    /** {@code declared ∩ possible(mode, threadSafe)}, for one {@code primitive}. */
    static boolean supports(Set<Primitive> declared, Mode mode, boolean threadSafe, Primitive primitive) {
        return declared.contains(primitive) && possible(mode, threadSafe).contains(primitive);
    }
}
