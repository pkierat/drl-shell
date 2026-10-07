package dev.kierat.drlshell.maven;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Decides whether a project's classpath can be handed to the shell as it stands. Maven lists a
 * project's output directories whether or not they exist, and the shell refuses a classpath entry
 * that is not on disk, so without this an uncompiled project fails with the shell's own "no such
 * path" instead of with what to run.
 *
 * <p>Two cases are told apart. A directory the project has sources for but has not yet produced is
 * a missing build, and is refused. A directory the project has no sources for (no tests, say) will
 * never exist, and is left out, to be reported. Every other entry is passed on untouched, in order:
 * the order decides which of two classes of the same name the shell sees.
 */
final class ClasspathCheck {

    private ClasspathCheck() {}

    /**
     * Either a {@code refusal} (and no entries), or the {@code entries} to start the shell with
     * and the {@code leftOut} that were dropped from them, each a directory that does not exist.
     */
    record Outcome(String refusal, List<String> entries, List<String> leftOut) {}

    /**
     * @param classpath the entries the selected scope resolved to
     * @param outputDirectory where the project's main classes are compiled to
     * @param testOutputDirectory where its test classes are compiled to; irrelevant unless
     *     {@code scope} is {@code test}
     * @param hasMainSources whether the project has any main source file
     * @param hasTestSources whether the project has any test source file
     * @param exists whether a path is on disk
     */
    static Outcome check(String scope, List<String> classpath, String outputDirectory, String testOutputDirectory,
            boolean hasMainSources, boolean hasTestSources, Predicate<String> exists) {
        if (hasMainSources && !exists.test(outputDirectory)) {
            return refused(outputDirectory, "mvn compile drlshell:run");
        }
        if ("test".equals(scope) && hasTestSources && !exists.test(testOutputDirectory)) {
            return refused(testOutputDirectory, "mvn test-compile drlshell:run -Ddrlshell.scope=test");
        }
        List<String> entries = new ArrayList<>();
        List<String> leftOut = new ArrayList<>();
        for (String entry : classpath) {
            (exists.test(entry) ? entries : leftOut).add(entry);
        }
        return new Outcome(null, entries, leftOut);
    }

    private static Outcome refused(String directory, String command) {
        return new Outcome("The project has not been compiled: " + directory + " does not exist. Compile it first,"
                + " in the same run: " + command, null, null);
    }
}
