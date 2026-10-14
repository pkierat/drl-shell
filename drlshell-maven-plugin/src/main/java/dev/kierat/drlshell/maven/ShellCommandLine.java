package dev.kierat.drlshell.maven;

import java.util.ArrayList;
import java.util.List;

/**
 * The command that starts the shell. A list, never one joined string, so a path containing a space
 * is one argument and nothing is re-split by a shell.
 */
final class ShellCommandLine {

    private ShellCommandLine() {}

    /**
     * {@code loadFiles} are absolute paths, each its own {@code --drl}, after the classpath they may
     * depend on. {@code pathSeparator} is the one the shell splits {@code --classpath} on.
     */
    static List<String> build(String pathSeparator, String java, String shellJar, List<String> classpath, List<String> loadFiles) {
        List<String> command = new ArrayList<>(List.of(java, "-jar", shellJar));
        if (!classpath.isEmpty()) {
            command.add("--classpath");
            command.add(String.join(pathSeparator, classpath));
        }
        for (String file : loadFiles) {
            command.add("--drl");
            command.add(file);
        }
        return command;
    }
}
