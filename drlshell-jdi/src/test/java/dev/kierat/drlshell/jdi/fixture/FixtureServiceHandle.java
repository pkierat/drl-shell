package dev.kierat.drlshell.jdi.fixture;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * {@code T-1}: one running {@link FixtureService}, started under {@code -agentlib:jdwp} on an
 * OS-chosen port ({@code address=127.0.0.1:0}), which the JDWP agent itself announces on the
 * process's own stdout as {@code "Listening for transport dt_socket at address: <port>"} -
 * measured directly against a real JVM before this class was written, not assumed from
 * documentation. {@code stdout} and {@code stderr} are merged, since both a JDWP handshake
 * problem and a Drools build failure are diagnostic text this class wants in one place.
 *
 * <p>{@link #close()} sends the process a normal termination signal (never {@code
 * destroyForcibly()} as the first move) so {@link FixtureService}'s own shutdown hook gets to
 * print its final {@code units}/{@code violations} report - which is what {@link #violations()}
 * reads back. A test that never asks for that report simply lets {@link #close()} do it and
 * ignores the result.
 */
public final class FixtureServiceHandle implements AutoCloseable {

    private static final Pattern PORT_LINE =
            Pattern.compile("Listening for transport dt_socket at address: (\\d+)");
    private static final Pattern STOPPED_LINE =
            Pattern.compile("fixture-stopped units=(\\d+) violations=(\\d+)");

    private final Process process;
    private final BufferedReader reader;
    private final int port;
    private final List<String> output = new CopyOnWriteArrayList<>();
    private final CountDownLatch readyLatch = new CountDownLatch(1);
    private final CountDownLatch stoppedLatch = new CountDownLatch(1);
    private final AtomicLong unitsCompleted = new AtomicLong(-1);
    private final AtomicInteger violations = new AtomicInteger(-1);

    private FixtureServiceHandle(Process process, BufferedReader reader, int port) {
        this.process = process;
        this.reader = reader;
        this.port = port;
    }

    /** Starts a fixture service with the default work period and window size. */
    public static FixtureServiceHandle start() throws IOException {
        return start(20, 50);
    }

    public static FixtureServiceHandle start(long periodMillis, int windowSize) throws IOException {
        return start(periodMillis, windowSize, Long.MAX_VALUE, false);
    }

    /**
     * As {@link #start(long, int)}, but the fixture stops calling any session method at all once
     * {@code activeForMillis} has elapsed since its own start - active long enough to satisfy
     * attach's preflight, quiescing on purpose afterward. What {@code T-4}'s own "an idle service
     * is reported, not hung on" scenario needs: a fixture indistinguishable from a working one
     * until the moment it deliberately goes silent - and silent means no further park is ever
     * offered again, not merely no further mutation.
     */
    public static FixtureServiceHandle start(long periodMillis, int windowSize, long activeForMillis)
            throws IOException {
        return start(periodMillis, windowSize, activeForMillis, false);
    }

    /**
     * As {@link #start(long, int, long)}, but past {@code activeForMillis} the fixture keeps
     * calling {@code fireAllRules()} on the same period forever instead of falling silent - the
     * fixture declares no rules, so it fires nothing and mutates nothing, but it is a bracketed
     * top-level operation and so still offers a park. What a measurement needing a stable,
     * repeatedly readable fact count needs, as opposed to {@code T-4}'s own idle scenario.
     */
    public static FixtureServiceHandle start(long periodMillis, int windowSize, long activeForMillis,
            boolean tickWhenQuiescent) throws IOException {
        return start(periodMillis, windowSize, activeForMillis, tickWhenQuiescent, null);
    }

    /**
     * As {@link #start(long, int, long, boolean)}, and once its active window has closed the
     * service also inserts {@code closingFact}, a {@code java.lang.String} - a second type of fact,
     * for a scenario that needs one.
     */
    public static FixtureServiceHandle start(long periodMillis, int windowSize, long activeForMillis,
            boolean tickWhenQuiescent, @Nullable String closingFact) throws IOException {
        String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String classpath = System.getProperty("java.class.path");

        List<String> command = new ArrayList<>(List.of(javaBin,
                "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0",
                "-cp", classpath,
                FixtureService.class.getName(),
                String.valueOf(periodMillis), String.valueOf(windowSize), String.valueOf(activeForMillis),
                String.valueOf(tickWhenQuiescent)));
        if (closingFact != null) {
            command.add(closingFact);
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Process process = builder.start();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

        FixtureServiceHandle handle = new FixtureServiceHandle(process, reader, awaitPort(process, reader));
        handle.startOutputPump();
        if (!handle.awaitReady(Duration.ofSeconds(10))) {
            handle.close();
            throw new IOException("fixture service never became ready; output so far:\n"
                    + String.join("\n", handle.output));
        }
        return handle;
    }

    /**
     * Reads stdout/stderr, synchronously and on the one {@link BufferedReader} this handle keeps
     * for its whole life, until the JDWP agent's own port announcement appears - before anything
     * else in this class exists, since every later read needs the port. {@link #startOutputPump()}
     * continues reading from the identical reader afterward; two readers over the same stream
     * would race for buffered bytes.
     */
    private static int awaitPort(Process process, BufferedReader reader) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            Matcher matcher = PORT_LINE.matcher(line);
            if (matcher.find()) {
                return Integer.parseInt(matcher.group(1));
            }
        }
        process.destroyForcibly();
        throw new IOException("fixture service exited before announcing a JDWP port");
    }

    private void startOutputPump() {
        Thread pump = new Thread(this::pump, "fixture-output-pump");
        pump.setDaemon(true);
        pump.start();
    }

    private void pump() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                output.add(line);
                if (line.startsWith("fixture-ready")) {
                    readyLatch.countDown();
                }
                Matcher stopped = STOPPED_LINE.matcher(line);
                if (stopped.find()) {
                    unitsCompleted.set(Long.parseLong(stopped.group(1)));
                    violations.set(Integer.parseInt(stopped.group(2)));
                    stoppedLatch.countDown();
                }
            }
        } catch (IOException e) {
            // the process died or the pipe closed - close()/awaitReady() are what notice and report it
        }
    }

    private boolean awaitReady(Duration timeout) throws IOException {
        try {
            if (!process.isAlive()) {
                throw new IOException("fixture service exited before becoming ready; output so far:\n"
                        + String.join("\n", output));
            }
            return readyLatch.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The port the JDWP agent is listening on, as reported by the agent itself. */
    public int port() {
        return port;
    }

    public long pid() {
        return process.pid();
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    /**
     * The fixture's own violation count, from its shutdown-hook report - valid only after
     * {@link #close()} (or {@link #stopAndAwaitReport()}) has run; {@code -1} beforehand or if
     * the process was killed before it could report.
     */
    public int violations() {
        return violations.get();
    }

    public long unitsCompleted() {
        return unitsCompleted.get();
    }

    /** Every line of merged stdout/stderr observed so far - diagnostic only. */
    public List<String> capturedOutput() {
        return Collections.unmodifiableList(output);
    }

    /**
     * Stops the fixture with a normal termination signal (giving its shutdown hook a chance to
     * report), waits for it to actually exit, and force-kills it only if it does not - never the
     * other order, which is what {@link #violations()} depends on.
     */
    public void stopAndAwaitReport() {
        // Closing stdin, not Process.destroy() (SIGTERM): measured directly that destroy() does
        // not reliably reach this fixture's own shutdown hook in every environment - FixtureService's
        // own class Javadoc carries the finding. Stdin closing is what it actually watches for.
        try {
            process.getOutputStream().close();
        } catch (java.io.IOException e) {
            // already gone - destroyForcibly() below is the fallback either way
        }
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            stoppedLatch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        stopAndAwaitReport();
    }
}
