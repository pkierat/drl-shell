package dev.kierat.drlshell.jdi;

import java.util.ArrayList;
import java.util.List;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

import dev.kierat.drlshell.spi.EngineRefusedException;

/**
 * {@code T-5} / {@code d-batch} of {@code docs/tasks/M20/jdi-machinery.adoc}: the shape a
 * working-memory read takes inside one park - invoke one aggregate accessor that answers a
 * collection, turn it into an array in one more invocation, read the array in one round trip,
 * then one {@code getValues} per fact. {@code N + 3} round trips for {@code N} facts, never
 * {@code N x F}.
 *
 * <p><b>{@code X1} answered:</b> the aggregate accessor is {@code KieSession.getObjects()} - the
 * public {@code kie-api} method, not a {@code drools-core} object-store field reached by name.
 * Both were candidates; {@code getObjects()} won because it is the same "reached by name, but at
 * least the name is a published contract" trade the rest of this module already makes for {@code
 * endOperation}/{@code opCounter} - reaching one layer deeper, into whatever concrete collection
 * {@code drools-core} happens to store facts in this version, would widen {@code DroolsInternals}
 * for a saving {@code T-5}'s own measurement did not show was needed.
 */
final class WorkingMemoryReader {

    /**
     * {@code d-bounds}' own round-trip budget for one listing, measured (T-5, on the machine this
     * was written on): 1/20/200/2000 facts held the park for 6.06/7.54/15.11/89.89 ms - well
     * inside {@code Q-18}'s own idle-wait bound and growing roughly linearly with the fact count.
     * 2000 is the largest size actually measured, so it is the default rather than a round
     * number guessed past it; a connector serving a deployment that tolerates a longer hold may
     * pass a larger budget of its own - this is a default, not a ceiling this class enforces on
     * every caller.
     */
    static final int DEFAULT_MAX_FACTS_PER_READ = 2000;

    private WorkingMemoryReader() {
    }

    /**
     * Every live fact, as its own {@link ObjectReference} - the aggregate-accessor half of
     * {@code d-batch}, always exactly 3 round trips regardless of how many facts come back.
     * {@code maxFacts} is {@code d-bounds}' own round-trip budget: a listing whose length would
     * exceed it is refused here, before a single per-fact round trip is attempted.
     */
    static List<ObjectReference> readAllFactReferences(ObjectReference sessionInstance, ReferenceType sessionType,
            ThreadReference thread, int maxFacts) {
        Method getObjects = soleMethod(sessionType, "getObjects", 0);
        Value objectsResult = invoke(sessionInstance, getObjects, thread);
        ObjectReference objectStore = (ObjectReference) objectsResult;

        Method toArray = soleMethod(objectStore.referenceType(), "toArray", 0);
        Value arrayResult = invoke(objectStore, toArray, thread);
        ArrayReference array = (ArrayReference) arrayResult;

        int length = array.length();
        if (length > maxFacts) {
            throw new EngineRefusedException("listing " + length + " facts exceeds this machinery's own "
                    + "per-park budget of " + maxFacts + " round trips - refused rather than holding the "
                    + "service thread for it");
        }

        List<Value> elements = array.getValues();
        List<ObjectReference> facts = new ArrayList<>(elements.size());
        for (Value element : elements) {
            facts.add((ObjectReference) element);
        }
        return facts;
    }

    /**
     * One fact's own fields, in one round trip ({@code ObjectReference.getValues(List<Field>)}) -
     * the per-fact half of {@code d-batch}. {@code fact.referenceType().fields()} is metadata
     * already resolved locally once a class is known to JDI, not a further round trip.
     */
    static java.util.Map<Field, Value> readAllFields(ObjectReference fact) {
        List<Field> fields = fact.referenceType().fields();
        return fact.getValues(fields);
    }

    private static Value invoke(ObjectReference target, Method method, ThreadReference thread) {
        try {
            return target.invokeMethod(thread, method, List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (InvalidTypeException | ClassNotLoadedException | IncompatibleThreadStateException
                | InvocationException e) {
            throw new IllegalStateException("could not invoke " + method.name(), e);
        }
    }

    private static Method soleMethod(ReferenceType type, String name, int argumentCount) {
        List<Method> candidates = type.methodsByName(name).stream()
                .filter(m -> m.argumentTypeNames().size() == argumentCount)
                .toList();
        if (candidates.isEmpty()) {
            throw new IllegalStateException(type.name() + " has no " + argumentCount + "-argument method named "
                    + name + " - the engine's internals changed underneath this machinery");
        }
        return candidates.get(0);
    }
}
