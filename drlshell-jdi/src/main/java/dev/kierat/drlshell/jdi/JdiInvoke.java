package dev.kierat.drlshell.jdi;

import java.util.List;

import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.ClassType;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;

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

    /**
     * {@code T-10}: JDI does not autobox. Measured directly, not assumed: passing a bare
     * primitive {@link Value} as the argument to a parameter declared {@code Object} (the
     * exact shape {@code FactType.set(Object, String, Object)} and {@code KieSession.setGlobal(
     * String, Object)} both need) fails with {@code InvalidTypeException: Can't assign primitive
     * value to object}. The fix is what the JVM itself would do: invoke the wrapper class's own
     * static {@code valueOf} - {@code Integer.valueOf(int)}, {@code Boolean.valueOf(boolean)},
     * and so on - which is an ordinary static invocation, needs no boxing on its own way in
     * (the parameter there really is the primitive type), and answers a genuine boxed object.
     * A {@code String}, an already-boxed value, or {@code null} passes through unchanged.
     */
    static Value box(VirtualMachine vm, ThreadReference thread, Value value) {
        if (!(value instanceof PrimitiveValue)) {
            return value;
        }
        record Wrapper(String primitiveTypeName, String wrapperClassName) {}
        Wrapper wrapper = switch (value) {
            case com.sun.jdi.IntegerValue ignored -> new Wrapper("int", "java.lang.Integer");
            case com.sun.jdi.LongValue ignored -> new Wrapper("long", "java.lang.Long");
            case com.sun.jdi.ShortValue ignored -> new Wrapper("short", "java.lang.Short");
            case com.sun.jdi.ByteValue ignored -> new Wrapper("byte", "java.lang.Byte");
            case com.sun.jdi.DoubleValue ignored -> new Wrapper("double", "java.lang.Double");
            case com.sun.jdi.FloatValue ignored -> new Wrapper("float", "java.lang.Float");
            case com.sun.jdi.BooleanValue ignored -> new Wrapper("boolean", "java.lang.Boolean");
            case com.sun.jdi.CharValue ignored -> new Wrapper("char", "java.lang.Character");
            default -> throw new IllegalStateException("unrecognized primitive value: " + value);
        };
        String primitiveTypeName = wrapper.primitiveTypeName();
        ClassType wrapperType = (ClassType) vm.classesByName(wrapper.wrapperClassName()).get(0);
        // Integer.valueOf has two 1-argument overloads - (int) and (String) - so argument count
        // alone (soleMethod's usual filter) is not enough here; the primitive's own type name
        // must match the parameter's exactly.
        Method valueOf = wrapperType.methodsByName("valueOf").stream()
                .filter(m -> m.argumentTypeNames().equals(List.of(primitiveTypeName)))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        wrapper.wrapperClassName() + " has no valueOf(" + primitiveTypeName + ")"));
        try {
            return wrapperType.invokeMethod(thread, valueOf, List.of(value), ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (InvalidTypeException | ClassNotLoadedException | IncompatibleThreadStateException
                | InvocationException e) {
            throw new IllegalStateException("could not box " + value, e);
        }
    }
}
