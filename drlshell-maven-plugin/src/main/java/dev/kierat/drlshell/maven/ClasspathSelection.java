package dev.kierat.drlshell.maven;

import java.util.List;

/**
 * Chooses which of a project's classpaths the shell is started with. The answer is the project's
 * own list, untouched: nothing is filtered, reordered or deduplicated, since the order is what
 * decides which of two classes of the same name the shell sees.
 */
final class ClasspathSelection {

    private ClasspathSelection() {}

    /**
     * @throws IllegalArgumentException if {@code scope} is neither {@code runtime} nor {@code test}
     */
    static List<String> select(String scope, List<String> runtime, List<String> test) {
        return switch (scope) {
            case "runtime" -> runtime;
            case "test" -> test;
            default -> throw new IllegalArgumentException(
                    "Unknown scope '" + scope + "': expected 'runtime' or 'test'");
        };
    }
}
