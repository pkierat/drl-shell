package dev.kierat.drlshell.maven;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** The files the shell is asked to load at start, as the absolute paths it is handed. */
final class LoadFiles {

    private LoadFiles() {}

    /**
     * Each entry trimmed, empty ones dropped, in the order given. A relative path means relative to
     * the project and not to wherever Maven was started, which in a multi-module build differ.
     */
    static List<String> resolve(List<String> entries, Path baseDirectory) {
        if (entries == null) {
            return List.of();
        }
        return entries.stream()
                .filter(Objects::nonNull) // Maven hands an empty element of a list over as null
                .map(String::strip)
                .filter(entry -> !entry.isEmpty())
                .map(entry -> baseDirectory.resolve(entry).toString())
                .toList();
    }
}
