package dev.kierat.drlshell.maven;

import java.util.ArrayList;
import java.util.List;

/**
 * The command that starts the shell. A list, never one joined string, so a path containing a space
 * is one argument and nothing is re-split by a shell.
 */
final class ShellCommandLine {

    private ShellCommandLine() {}

    /** {@code loadFiles} are absolute paths, each its own {@code --drl}, after the classpath they may depend on. */
    static List<String> build(String java, String shellJar, List<String> classpath, List<String> loadFiles) {
        List<String> command = new ArrayList<>(List.of(java, "-jar", shellJar));
        if (!classpath.isEmpty()) {
            command.add("--classpath");
            // The shell splits this option on ':' on every platform, so ':' and not
            // File.pathSeparator: joining with ';' on Windows would hand it one unsplit entry.
            command.add(String.join(":", classpath));
        }
        for (String file : loadFiles) {
            command.add("--drl");
            command.add(file);
        }
        return command;
    }
}
