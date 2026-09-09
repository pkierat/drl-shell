package dev.kierat.drlshell.jdi;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;

import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineUnavailableException;

/**
 * {@code T-2} of {@code docs/tasks/M20/jdi-machinery.adoc}: the transport's two ends, opened and
 * lost, both ordinary named results. {@link #attach} connects over {@code com.sun.jdi.SocketAttach}
 * and runs the preflight every later task depends on before it ever hands back a usable
 * attachment - a target can be attachable and still useless in ways worth refusing up front
 * rather than failing confusingly three commands later.
 *
 * <p><b>{@code T-4}:</b> {@link #park} is the one entry point every read/write primitive built on
 * this class uses to reach a quiescent instant ({@code d-park}) - the same {@link Park} the
 * preflight's own {@code isThreadSafe()} check uses, constructed once, right after the session is
 * located and before {@link #attach} even knows whether the attachment will succeed.
 */
public final class JdiAttachment implements AutoCloseable {

    private static final Duration PREFLIGHT_PARK_TIMEOUT = Duration.ofSeconds(5);

    /** {@code d-bounds}: the default wait for a quiescent instant - never unbounded. */
    public static final Duration DEFAULT_PARK_TIMEOUT = Duration.ofMillis(2000);

    private final VirtualMachine vm;
    private final ReferenceType sessionType;
    private final ObjectReference sessionInstance;
    private final Park park;

    private JdiAttachment(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance,
            Park park) {
        this.vm = vm;
        this.sessionType = sessionType;
        this.sessionInstance = sessionInstance;
        this.park = park;
    }

    /**
     * Attaches to {@code host:port} and runs the whole preflight: {@code canBeModified},
     * {@code canGetInstanceInfo}, the session class is loaded, exactly one instance exists, and
     * it reports {@code isThreadSafe()}. Every refusal disposes the connection before answering -
     * a {@link AttachOutcome.Refused} never leaves a connection open behind it.
     */
    public static AttachOutcome attach(String host, int port, Duration connectTimeout) {
        VirtualMachine vm;
        try {
            vm = connectSocket(host, port, connectTimeout);
        } catch (IOException | IllegalConnectorArgumentsException e) {
            return new AttachOutcome.Refused("could not connect to " + host + ":" + port + ": " + e.getMessage());
        }

        try {
            if (!vm.canBeModified()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the connection to " + host + ":" + port + " is read-only (canBeModified=false); "
                                + "no invocation is possible at all");
            }
            if (!vm.canGetInstanceInfo()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the connection to " + host + ":" + port + " cannot enumerate instances "
                                + "(canGetInstanceInfo=false); the session cannot be located");
            }

            List<ReferenceType> classes = vm.classesByName(DroolsInternals.SESSION_CLASS);
            if (classes.isEmpty()) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the target has no loaded class " + DroolsInternals.SESSION_CLASS);
            }
            ReferenceType sessionType = classes.get(0);

            List<ObjectReference> instances = sessionType.instances(0);
            if (instances.size() != 1) {
                vm.dispose();
                return new AttachOutcome.Refused("expected exactly one " + DroolsInternals.SESSION_CLASS
                        + " instance, found " + instances.size());
            }
            ObjectReference sessionInstance = instances.get(0);
            Park park = new Park(vm, sessionType);

            boolean threadSafe = park.run(PREFLIGHT_PARK_TIMEOUT,
                    thread -> invokeIsThreadSafe(sessionType, sessionInstance, thread));
            if (!threadSafe) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session reports isThreadSafe()=false; opCounter is not maintained and the "
                                + "quiescent-instant this machinery relies on would be meaningless");
            }

            return new AttachOutcome.Attached(new JdiAttachment(vm, sessionType, sessionInstance, park));
        } catch (EngineIdleException e) {
            vm.dispose();
            return new AttachOutcome.Refused("the service never quiesced during preflight: " + e.getMessage());
        } catch (VMDisconnectedException e) {
            return new AttachOutcome.Refused("the target disconnected during preflight: " + e.getMessage());
        }
    }

    private static VirtualMachine connectSocket(String host, int port, Duration connectTimeout)
            throws IOException, IllegalConnectorArgumentsException {
        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> "com.sun.jdi.SocketAttach".equals(c.name()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no com.sun.jdi.SocketAttach connector registered"));
        Map<String, Connector.Argument> args = connector.defaultArguments();
        args.get("hostname").setValue(host);
        args.get("port").setValue(String.valueOf(port));
        args.get("timeout").setValue(String.valueOf(connectTimeout.toMillis()));
        return connector.attach(args);
    }

    private static boolean invokeIsThreadSafe(ReferenceType sessionType, ObjectReference sessionInstance,
            ThreadReference thread) {
        Value result = invoke(sessionInstance, soleMethod(sessionType, DroolsInternals.IS_THREAD_SAFE_METHOD),
                thread);
        return result instanceof BooleanValue booleanValue && booleanValue.value();
    }

    private static Value invoke(ObjectReference target, Method method, ThreadReference thread) {
        try {
            return target.invokeMethod(thread, method, List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
        } catch (InvalidTypeException | ClassNotLoadedException | IncompatibleThreadStateException
                | InvocationException e) {
            throw new IllegalStateException("could not invoke " + method.name(), e);
        }
    }

    private static Method soleMethod(ReferenceType type, String name) {
        List<Method> methods = type.methodsByName(name);
        if (methods.isEmpty()) {
            throw new IllegalStateException(type.name() + " has no method named " + name
                    + " - the engine's internals changed underneath this machinery");
        }
        return methods.get(0);
    }

    /**
     * The one entry point every read/write primitive parks through ({@code d-park}). {@code
     * work} runs against the suspended session thread and may invoke as many times as it needs
     * ({@code d-batch}) before returning; every {@link VMDisconnectedException} it lets escape,
     * and every one this call itself hits while waiting, becomes {@link EngineUnavailableException}
     * rather than a raw JDI type crossing this module's own boundary.
     */
    <T> T park(Duration waitBound, Park.ParkedWork<T> work) {
        try {
            return park.run(waitBound, work);
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    <T> T park(Park.ParkedWork<T> work) {
        return park(DEFAULT_PARK_TIMEOUT, work);
    }

    /**
     * A real round trip to the target - {@code Q-2}'s own structural walk, at the cheapest
     * granularity that still proves the connection is alive: re-counting instances of the
     * session class. Every {@code VMDisconnectedException} from here or anything built on this
     * class becomes {@link EngineUnavailableException} - the transport's own second named bound
     * ({@code d-bounds}).
     */
    public boolean stillHasExactlyOneSessionInstance() {
        try {
            return sessionType.instances(0).size() == 1;
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    /** The session's own JDI object identity - {@code d-ids}' own foundation, from {@code T-7}. */
    long sessionUniqueId() {
        try {
            return sessionInstance.uniqueID();
        } catch (VMDisconnectedException e) {
            throw new EngineUnavailableException("the target disconnected: " + e.getMessage(), e);
        }
    }

    ReferenceType sessionType() {
        return sessionType;
    }

    ObjectReference sessionInstance() {
        return sessionInstance;
    }

    VirtualMachine virtualMachine() {
        return vm;
    }

    @Override
    public void close() {
        try {
            vm.dispose();
        } catch (VMDisconnectedException e) {
            // already gone - closing an attachment to a target that died first is not a failure
        }
    }
}
