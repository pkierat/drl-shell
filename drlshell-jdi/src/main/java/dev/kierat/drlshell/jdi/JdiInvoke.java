package dev.kierat.drlshell.jdi;

import java.util.List;

import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

/**
 * The one place {@code ObjectReference.invokeMethod} is called from - every read primitive built
 * on {@link Park} shares this rather than each catching JDI's four checked invocation exceptions
 * itself. Every invocation here assumes it is already running inside a park, against a thread
 * that park suspended and the park's own request already disabled ({@code Q-18}'s hazard);
 * nothing here parks or disables anything itself.
 */
final class JdiInvoke {

    private JdiInvoke() {
    }

    /** Invokes the sole method named {@code name} taking {@code argumentCount} arguments. */
    static Value invoke(ObjectReference target, ThreadReference thread, String name, int argumentCount,
            List<Value> arguments) {
        return invoke(target, thread, soleMethod(target.referenceType(), name, argumentCount), arguments);
    }

    /** As {@link #invoke(ObjectReference, ThreadReference, String, int, List)}, no arguments. */
    static Value invokeNoArg(ObjectReference target, ThreadReference thread, String name) {
        return invoke(target, thread, name, 0, List.of());
    }

    static Value invoke(ObjectReference target, ThreadReference thread, Method method, List<Value> arguments) {
        try {
            return target.invokeMethod(thread, method, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (InvalidTypeException | ClassNotLoadedException | IncompatibleThreadStateException
                | InvocationException e) {
            throw new IllegalStateException("could not invoke " + method.name(), e);
        }
    }

    /**
     * The sole {@code argumentCount}-argument method named {@code name} on {@code type} - a
     * synthetic bridge method (the compiler's own stand-in for a covariant-return override, e.g.
     * {@code TupleImpl.getNext()} narrowing a supertype's return type) is filtered out first, so
     * this always resolves to the real method a caller reading the source would mean.
     */
    static Method soleMethod(ReferenceType type, String name, int argumentCount) {
        List<Method> candidates = type.methodsByName(name).stream()
                .filter(m -> m.argumentTypeNames().size() == argumentCount)
                .toList();
        List<Method> nonBridge = candidates.stream().filter(m -> !m.isBridge()).toList();
        List<Method> preferred = nonBridge.isEmpty() ? candidates : nonBridge;
        if (preferred.isEmpty()) {
            throw new IllegalStateException(type.name() + " has no " + argumentCount + "-argument method named "
                    + name + " - the engine's internals changed underneath this machinery");
        }
        return preferred.get(0);
    }

    /**
     * Every element of a {@code java.util.Collection} mirror, batched: one invocation of {@link
     * DroolsInternals#TO_ARRAY_METHOD}, then one round trip ({@code ArrayReference.getValues()})
     * for every element - {@code d-batch}.
     */
    static List<Value> collectionElements(ObjectReference collection, ThreadReference thread) {
        Value arrayValue = invokeNoArg(collection, thread, DroolsInternals.TO_ARRAY_METHOD);
        return ((com.sun.jdi.ArrayReference) arrayValue).getValues();
    }
}
