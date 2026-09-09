package dev.kierat.drlshell.jdi;

/**
 * Every Drools-internal name this module names by string rather than by import (`d-strings` of
 * `docs/tasks/M20/jdi-machinery.adoc`). This module never depends on {@code kie-api} or {@code
 * drools-core} - every Drools type it touches lives in another process and is reached as a JDI
 * {@code ReferenceType}/{@code Field}/{@code Method} mirror looked up by name - so the coupling to
 * a Drools upgrade is exactly this one file and the characterization test that pins it ({@code
 * d-pin}, {@code DroolsInternalsCharacterizationIT}).
 *
 * <p>{@code ImportGuardTest} enforces that nothing else in {@code src/main/java} names {@code
 * org.drools}/{@code org.kie} at all - a class name held as a string here is not an import, and
 * is the whole point.
 */
public final class DroolsInternals {

    /** The session class {@code Q-18} parks against - measured on an ordinary session. */
    public static final String SESSION_CLASS = "org.drools.kiesession.session.StatefulKnowledgeSessionImpl";

    /** {@code Q-18}: brackets every public session operation; parked at its exit, where it reads 0. */
    public static final String END_OPERATION_METHOD = "endOperation";

    /** {@code Q-18}: the field the park's quiescent instant is read from. */
    public static final String OP_COUNTER_FIELD = "opCounter";

    /** {@code Q-18}'s third caveat: false means opCounter is not maintained at all. */
    public static final String IS_THREAD_SAFE_METHOD = "isThreadSafe";

    private DroolsInternals() {
    }
}
