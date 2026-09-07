package dev.kierat.drlshell.fixtures;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Compiles a Java source into a directory - or a jar - that the test JVM's own classpath does not
 * contain.
 *
 * <p>This exists because every classpath assertion is otherwise vacuous. The story is that a type
 * reachable only through the <em>session</em> classpath becomes nameable in DRL; a fixture class
 * living in {@code src/test/java} is already visible to the parent classloader every {@code
 * SessionClassLoader} delegates to, so it would resolve identically whether or not the classloader
 * fix is present. Only a class compiled somewhere the test JVM has never looked can tell the two
 * apart.
 *
 * <p>Uses {@code javax.tools} rather than shipping pre-compiled bytes: the class files stay
 * readable as source, and they are compiled by the same JDK that runs the test, so they can never
 * be stale against the {@code maven.compiler.release} the project targets.
 */
public final class CompiledClasses {

    private CompiledClasses() {
    }

    /**
     * Compiles {@code source} - one top-level class, whose package and name are taken from the
     * source itself - into a fresh {@code classes} directory under {@code workingDirectory},
     * and returns that directory.
     */
    public static Path intoDirectory(Path workingDirectory, String binaryName, String source) {
        return intoDirectory(workingDirectory, "classes", List.of(new Unit(binaryName, source)));
    }

    /** As {@link #intoDirectory(Path, String, String)}, for several classes compiled together. */
    public static Path intoDirectory(Path workingDirectory, String outputDirectoryName, List<Unit> units) {
        try {
            Path output = Files.createDirectories(workingDirectory.resolve(outputDirectoryName));
            compile(output, units);
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Compiles {@code source} and packs the resulting class files into a jar at
     * {@code workingDirectory/<jarName>}, returning the jar's path. The intermediate
     * directory is left behind deliberately: it is inside the caller's own temporary
     * directory, and deleting it would only hide it from a failing test's diagnosis.
     */
    public static Path intoJar(Path workingDirectory, String jarName, String binaryName, String source) {
        Path classes = intoDirectory(workingDirectory, jarName + ".contents",
                List.of(new Unit(binaryName, source)));
        Path jar = workingDirectory.resolve(jarName);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> tree = Files.walk(classes)) {
            for (Path file : tree.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }

    private static void compile(Path output, List<Unit> units) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                    "no system Java compiler: these tests need a JDK, not a JRE");
        }
        List<JavaFileObject> sources = units.stream()
                .map(unit -> (JavaFileObject) new InMemorySource(unit.binaryName(), unit.source()))
                .toList();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            List<String> options = List.of("-d", output.toString());
            boolean ok = compiler.getTask(null, files, null, options, null, sources).call();
            if (!ok) {
                throw new IllegalStateException("fixture source did not compile: " + units);
            }
        }
    }

    /** One compilation unit: its binary name, e.g. {@code com.acme.pricing.Order}, and its source. */
    public record Unit(String binaryName, String source) {
    }

    private static final class InMemorySource extends SimpleJavaFileObject {

        private final String source;

        private InMemorySource(String binaryName, String source) {
            super(URI.create("string:///" + binaryName.replace('.', '/') + Kind.SOURCE.extension),
                    Kind.SOURCE);
            this.source = source;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return new String(source.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        }
    }
}
