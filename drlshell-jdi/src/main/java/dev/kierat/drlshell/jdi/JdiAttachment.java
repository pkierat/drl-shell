package dev.kierat.drlshell.jdi;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.ClassNotLoadedException;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvalidTypeException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.MethodExitRequest;

import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineUnavailableException;

/**
 * {@code T-2} of {@code docs/tasks/M20/jdi-machinery.adoc}: the transport's two ends, opened and
 * lost, both ordinary named results. {@link #attach} connects over {@code com.sun.jdi.SocketAttach}
 * and runs the preflight every later task depends on before it ever hands back a usable
 * attachment - a target can be attachable and still useless in ways worth refusing up front
 * rather than failing confusingly three commands later.
 *
 * <p><b>The preflight's last check, {@code isThreadSafe()}, needs a value invoked from the target
 * - not merely read structurally - and invocation needs a thread suspended by an event, not by
 * {@code vm.suspend()} ({@code Q-1}, measured).</b> This class therefore performs one minimal,
 * self-contained park purely to answer that one question, before any of {@code T-4}'s general
 * park machinery exists to reuse; {@code T-4}'s own commit replaces this method's body with a
 * call onto that shared machinery once it exists, changing nothing this class promises.
 */
public final class JdiAttachment implements AutoCloseable {

    private static final Duration PREFLIGHT_PARK_TIMEOUT = Duration.ofSeconds(5);

    private final VirtualMachine vm;
    private final ReferenceType sessionType;
    private final ObjectReference sessionInstance;

    private JdiAttachment(VirtualMachine vm, ReferenceType sessionType, ObjectReference sessionInstance) {
        this.vm = vm;
        this.sessionType = sessionType;
        this.sessionInstance = sessionInstance;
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

            boolean threadSafe = readIsThreadSafePreflight(vm, sessionType, sessionInstance);
            if (!threadSafe) {
                vm.dispose();
                return new AttachOutcome.Refused(
                        "the session reports isThreadSafe()=false; opCounter is not maintained and the "
                                + "quiescent-instant this machinery relies on would be meaningless");
            }

            return new AttachOutcome.Attached(new JdiAttachment(vm, sessionType, sessionInstance));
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

    /**
     * The one-shot park {@code T-4} generalizes: enable a {@code MethodExitRequest} on {@code
     * endOperation}, wait for it (bounded - a quiet service never offers one, {@code Q-10}),
     * invoke {@code isThreadSafe()} on the event's own suspended thread, disable the request
     * before invoking is not needed here since invocation happens from inside the very event that
     * suspended the thread - and resume.
     */
    private static boolean readIsThreadSafePreflight(VirtualMachine vm, ReferenceType sessionType,
            ObjectReference sessionInstance) {
        EventRequestManager erm = vm.eventRequestManager();
        MethodExitRequest request = erm.createMethodExitRequest();
        request.addClassFilter(sessionType);
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        request.enable();
        try {
            EventQueue queue = vm.eventQueue();
            long deadlineNanos = System.nanoTime() + PREFLIGHT_PARK_TIMEOUT.toNanos();
            while (true) {
                long remainingMillis = Duration.ofNanos(deadlineNanos - System.nanoTime()).toMillis();
                if (remainingMillis <= 0) {
                    throw new EngineIdleException(
                            "no quiescent instant observed within " + PREFLIGHT_PARK_TIMEOUT
                                    + " while checking isThreadSafe()");
                }
                EventSet events = waitForEvents(queue, remainingMillis);
                if (events == null) {
                    continue;
                }
                try {
                    for (Event event : events) {
                        if (event instanceof MethodExitEvent exitEvent
                                && exitEvent.method().name().equals(DroolsInternals.END_OPERATION_METHOD)) {
                            // Q-18's measured hazard: invoking with this request still enabled
                            // raises a nested exit event for isThreadSafe() itself (it is a
                            // method of the same class), which suspends the invoking thread
                            // again and the call never returns. Must be disabled first.
                            request.disable();
                            return invokeIsThreadSafe(sessionType, sessionInstance, exitEvent.thread());
                        }
                    }
                } finally {
                    events.resume();
                }
            }
        } finally {
            request.disable();
        }
    }

    private static EventSet waitForEvents(EventQueue queue, long timeoutMillis) {
        try {
            return queue.remove(timeoutMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineIdleException("interrupted while waiting for a quiescent instant");
        }
    }

    private static boolean invokeIsThreadSafe(ReferenceType sessionType, ObjectReference sessionInstance,
            ThreadReference thread) {
        Method isThreadSafe = soleMethod(sessionType, DroolsInternals.IS_THREAD_SAFE_METHOD);
        try {
            Value result = sessionInstance.invokeMethod(thread, isThreadSafe, List.of(),
                    ObjectReference.INVOKE_SINGLE_THREADED);
            return result instanceof BooleanValue booleanValue && booleanValue.value();
        } catch (InvalidTypeException | ClassNotLoadedException | IncompatibleThreadStateException
                | InvocationException e) {
            throw new IllegalStateException("could not invoke " + DroolsInternals.IS_THREAD_SAFE_METHOD, e);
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
