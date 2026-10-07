package dev.kierat.drlshell.maven;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs a real {@code mvn} against a copy of the fixture project, using this module's plugin as it
 * was packaged - the jar in {@code target/}, never its classes - so an IT sees what a user's
 * Maven would see.
 *
 * <p>The packaged plugin and what it needs are laid out in a repository of their own under
 * {@code target/}, and the nested Maven chains the real local repository behind it
 * ({@code maven.repo.local.tail}): the project's own artifacts are found only in the staged one,
 * and everything else - compiler plugin, the fixture's dependency - is read from where it is
 * already cached. Nothing is ever installed into the real repository, and nothing is downloaded
 * twice.
 *
 * <p>Standard input is always supplied and closed, and a run has a hard timeout, so nothing a test
 * starts can wait on a terminal (or on anything else) forever.
 */
final class NestedMaven {

    /** What a run produced: the exit status, everything printed (both streams, in order), and how long it took. */
    record Result(int exitCode, String output, Duration elapsed) {
    }

    private static final Duration TIMEOUT = Duration.ofMinutes(3);

    private static final String VERSION = property("drlshell.version");

    /** The goal by full coordinates: the fixture does not declare the plugin. */
    static final String RUN_GOAL = "dev.kierat:drlshell-maven-plugin:" + VERSION + ":run";

    private static Path stagedRepository;

    private final Path projectDir;

    private java.io.RandomAccessFile heldStandardInput;

    private NestedMaven(Path projectDir) {
        this.projectDir = projectDir;
    }

    /** Copies the fixture into {@code destination}, so no run ever writes a {@code target/} into the source tree. */
    static NestedMaven fixtureIn(Path destination) {
        try {
            Path source = Path.of(NestedMaven.class.getResource("/fixture-project").toURI());
            try (Stream<Path> files = Files.walk(source)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    Path target = destination.resolve(source.relativize(file).toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(file, target);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        return new NestedMaven(destination);
    }

    /** Runs {@code mvn -B <args>} in the project with {@code stdin} on its standard input. */
    Result run(String stdin, String... args) {
        Path repository = stage();
        List<String> command = new ArrayList<>();
        command.add(Path.of(property("maven.home"), "bin", "mvn").toString());
        command.add("-B");
        command.add("-Dmaven.repo.local=" + repository);
        command.add("-Dmaven.repo.local.tail=" + property("real.local.repository"));
        command.addAll(List.of(args));

        ProcessBuilder builder = new ProcessBuilder(command).directory(projectDir.toFile()).redirectErrorStream(true);
        // This build's own options say how *it* is to run; the nested build is a different one.
        builder.environment().remove("MAVEN_OPTS");
        builder.environment().remove("MAVEN_ARGS");

        long start = System.nanoTime();
        try {
            Process process = builder.start();
            Thread writer = Thread.ofVirtual().start(() -> {
                try (var in = process.getOutputStream()) {
                    in.write(stdin.getBytes(StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                    // the process ended without reading its input; the exit status says why
                }
            });
            // Drained on a thread of its own so a full pipe can never stall the child.
            var reader = new java.util.concurrent.CompletableFuture<String>();
            Thread.ofVirtual().start(() -> {
                try (InputStream out = process.getInputStream()) {
                    reader.complete(new String(out.readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    reader.completeExceptionally(e);
                }
            });

            if (!process.waitFor(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor();
                fail("mvn did not finish within " + TIMEOUT + " (" + command + "). Output so far:\n"
                        + reader.getNow("<unavailable>"));
            }
            writer.join();
            String output = reader.get(10, TimeUnit.SECONDS);
            return new Result(process.exitValue(), output, Duration.ofNanos(System.nanoTime() - start));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Starts {@code mvn -B <args>} with standard input left open and nothing written to it, so
     * whatever the goal starts sits waiting for a script. Standard input is a named pipe that this
     * object also holds open for reading and writing: a plain pipe from the JVM would be closed by
     * the JDK the moment the process exited, and a shell that sees that end of input leaves on its
     * own - which would make "the shell outlived its Maven" impossible to observe. Needs
     * {@code mkfifo}, so POSIX only. Call {@link #releaseStandardInput} when done. Output goes to {@code nested-output.log}
     * in the project, so nothing has to drain a pipe. The caller owns the process and must end it
     * and everything under it, whatever happens - this method has no timeout of its own.
     */
    Process startWithOpenStandardInput(String... args) {
        List<String> command = new ArrayList<>();
        command.add(Path.of(property("maven.home"), "bin", "mvn").toString());
        command.add("-B");
        command.add("-Dmaven.repo.local=" + stage());
        command.add("-Dmaven.repo.local.tail=" + property("real.local.repository"));
        command.addAll(List.of(args));
        Path fifo = projectDir.resolve("stdin.fifo");
        try {
            new ProcessBuilder("mkfifo", fifo.toString()).inheritIO().start().waitFor();
            // read-write on a FIFO does not block waiting for the other end, and keeps it open
            heldStandardInput = new java.io.RandomAccessFile(fifo.toFile(), "rw");
            ProcessBuilder builder = new ProcessBuilder(command).directory(projectDir.toFile())
                    .redirectInput(fifo.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(projectDir.resolve("nested-output.log").toFile());
            builder.environment().remove("MAVEN_OPTS");
            builder.environment().remove("MAVEN_ARGS");
            return builder.start();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Closes what {@link #startWithOpenStandardInput} held open. */
    void releaseStandardInput() {
        try {
            if (heldStandardInput != null) {
                heldStandardInput.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Lays the plugin, the shaded shell it carries, and their parent pom into an isolated
     * repository in standard layout - once per JVM. Only the poms the nested Maven actually reads
     * are copied: the plugin excludes every transitive of the dist artifact, so nothing below
     * {@code drlshell-dist} is ever asked for.
     */
    private static synchronized Path stage() {
        if (stagedRepository == null) {
            Path root = Path.of(property("drlshell.root"));
            Path repository = Path.of(property("staged.repository"));
            try {
                if (Files.exists(repository)) {
                    try (Stream<Path> files = Files.walk(repository)) {
                        files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                    }
                }
                deploy(repository, "drlshell-parent", root.resolve("pom.xml"), null);
                deploy(repository, "drlshell-dist", root.resolve("drlshell-dist/pom.xml"),
                        root.resolve("drlshell-dist/target/drlshell.jar"));
                deploy(repository, "drlshell-maven-plugin", root.resolve("drlshell-maven-plugin/pom.xml"),
                        Path.of(property("plugin.jar")));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            stagedRepository = repository;
        }
        return stagedRepository;
    }

    private static void deploy(Path repository, String artifactId, Path pom, Path jar) throws IOException {
        Path directory = repository.resolve("dev/kierat").resolve(artifactId).resolve(VERSION);
        Files.createDirectories(directory);
        Files.copy(pom, directory.resolve(artifactId + "-" + VERSION + ".pom"));
        if (jar != null) {
            Files.copy(jar, directory.resolve(artifactId + "-" + VERSION + ".jar"));
        }
    }

    private static String property(String name) {
        String value = System.getProperty(name);
        if (value == null) {
            throw new IllegalStateException("system property " + name + " is not set; failsafe sets it in the pom");
        }
        return value;
    }
}
