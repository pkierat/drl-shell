package dev.kierat.drlshell.acceptance;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import java.time.Duration;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;
import dev.kierat.drlshell.spi.EngineUnavailableException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * The service an attached scenario is pointed at - one scripted {@link Engine} shared by every
 * step class that needs one, held per scenario the way {@link SessionRouterFixture} is.
 *
 * <p><b>Added by the post-M19 review's own {@code Y9}:</b> {@code US-42} and {@code US-43}
 * shipped in M18 with no acceptance feature at all, proved only by JUnit tests over doubles
 * written per test - which is why the four branches finding {@code Y1} names went unnoticed.
 * This is the one double those features drive, and it behaves like a service rather than like a
 * stub: it holds facts, it can be read-only, and it can be told to fail the way a real one does.
 */
public class AttachmentFixture {

    /** How the service misbehaves, when a scenario asks it to. */
    public enum Fault { NONE, IDLE, UNREACHABLE }

    private final ScriptedEngine engine = new ScriptedEngine();

    public ScriptedEngine engine() {
        return engine;
    }

    /** A service: facts with ids, declared types, globals, a generation, and optional faults. */
    public static final class ScriptedEngine implements Engine {

        private final Map<Integer, FactSnapshot> facts = new LinkedHashMap<>();
        private final Map<String, String> globals = new LinkedHashMap<>();
        private boolean readOnly;
        private Fault fault = Fault.NONE;
        private long generation;
        private int nextId = 1;
        private int fires;
        // M24 T-9: scriptable AWAIT, the identical "behaves like a service" shape this class
        // already has for reads/writes - a scenario decides whether the next await() triggers,
        // and this class remembers what it was asked to wait for and whether it was resumed.
        private AwaitResult scriptedAwaitResult = AwaitResult.TRIGGERED;
        private boolean resumed;
        private OperationBoundary lastAwaitedBoundary;
        private Duration lastAwaitedDeadline;

        public void beReadOnly() {
            readOnly = true;
        }

        public void fail(Fault how) {
            fault = how;
        }

        /** A server restart: every id minted before it belongs to a session that no longer exists. */
        public void restart() {
            generation++;
            // A restarted service holds nothing the old one held - which is exactly why the id
            // has to be reported stale rather than merely absent: "retracted" and "belonged to
            // an incarnation that is gone" are different facts about the world (US-42).
            facts.clear();
        }

        public int addFact(String name) {
            int id = nextId++;
            facts.put(id, new FactSnapshot(new FactRef(id, generation), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"" + name + "\""))));
            return id;
        }

        public void declareGlobal(String name) {
            globals.put(name, "null");
        }

        public boolean hasFact(int id) {
            return facts.containsKey(id);
        }

        public int factCount() {
            return facts.size();
        }

        public int fires() {
            return fires;
        }

        public String globalValue(String name) {
            return globals.get(name);
        }

        public void scriptAwaitResult(AwaitResult result) {
            scriptedAwaitResult = result;
        }

        public boolean wasResumed() {
            return resumed;
        }

        public OperationBoundary lastAwaitedBoundary() {
            return lastAwaitedBoundary;
        }

        public Duration lastAwaitedDeadline() {
            return lastAwaitedDeadline;
        }

        private void checkReachable() {
            switch (fault) {
                case IDLE -> throw new EngineIdleException(
                        "no traffic reached the park point within 2000ms");
                case UNREACHABLE -> throw new EngineUnavailableException("the connection was dropped");
                case NONE -> { /* the service is answering */ }
            }
        }

        private void checkCurrent(FactRef ref) {
            if (ref.engineGeneration() != generation) {
                throw new EngineStaleReferenceException("$" + ref.id()
                        + " belongs to a session that no longer exists - the service restarted");
            }
        }

        @Override public boolean supports(Primitive primitive) {
            boolean write = primitive == Primitive.INSERT || primitive == Primitive.UPDATE
                    || primitive == Primitive.DELETE || primitive == Primitive.FIRE
                    || primitive == Primitive.FIRE_AGENDA_GROUP || primitive == Primitive.SET_GLOBAL;
            if (write) {
                return !readOnly;
            }
            return primitive == Primitive.FACT || primitive == Primitive.FACTS
                    || primitive == Primitive.TYPES || primitive == Primitive.GLOBALS
                    || primitive == Primitive.PENDING_ACTIVATIONS || primitive == Primitive.RULES
                    || primitive == Primitive.AWAIT;
        }

        @Override public OptionalLong engineGeneration() {
            return OptionalLong.of(generation);
        }

        @Override public List<TypeDescriptor> types() {
            checkReachable();
            return List.of(new TypeDescriptor("Person",
                    List.of(new FieldDescriptor("name", "String"))));
        }

        @Override public List<FactSnapshot> facts(String typeName) {
            checkReachable();
            return facts.values().stream()
                    .filter(snapshot -> typeName == null || snapshot.typeName().equals(typeName))
                    .toList();
        }

        @Override public Optional<FactSnapshot> fact(FactRef ref) {
            checkReachable();
            checkCurrent(ref);
            return Optional.ofNullable(facts.get(ref.id()));
        }

        @Override public List<GlobalDescriptor> globals() {
            checkReachable();
            return globals.entrySet().stream()
                    .map(entry -> new GlobalDescriptor(entry.getKey(), "String", entry.getValue()))
                    .toList();
        }

        @Override public boolean delete(FactRef ref) {
            checkReachable();
            checkCurrent(ref);
            return facts.remove(ref.id()) != null;
        }

        @Override public Optional<FactSnapshot> insert(String expression) {
            checkReachable();
            int id = nextId++;
            FactSnapshot snapshot = new FactSnapshot(new FactRef(id, generation), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"inserted\"")));
            facts.put(id, snapshot);
            return Optional.of(snapshot);
        }

        @Override public Optional<FactSnapshot> update(FactRef ref, String expression) {
            checkReachable();
            checkCurrent(ref);
            FactSnapshot replaced = new FactSnapshot(new FactRef(ref.id(), generation), "Person",
                    List.of(new FactSnapshot.Field("name", "String", "\"updated\"")));
            facts.put(ref.id(), replaced);
            return Optional.of(replaced);
        }

        @Override public Optional<FireReport> fire(int bound) {
            checkReachable();
            fires++;
            return Optional.of(new FireReport.Completed(0, List.of(), false, ""));
        }

        @Override public Optional<String> setGlobal(String name, String expression) {
            checkReachable();
            globals.put(name, expression);
            return Optional.of(expression);
        }

        @Override public AwaitResult await(OperationBoundary trigger, Duration deadline) {
            checkReachable();
            lastAwaitedBoundary = trigger;
            lastAwaitedDeadline = deadline;
            return scriptedAwaitResult;
        }

        @Override public void resume() {
            resumed = true;
        }
    }
}
