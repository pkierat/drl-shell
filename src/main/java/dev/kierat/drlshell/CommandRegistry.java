package dev.kierat.drlshell;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Maps a command name to the {@link ShellCommand} that handles it (solution-design.adoc D-8).
 * Populated once, at {@link Shell} construction, from the fixed list of commands this version
 * ships; nothing registers or unregisters a command afterwards.
 *
 * <p>D-8's accepted trade-off — no compile-time exhaustiveness, unlike a sealed hierarchy — is
 * bought back by {@link #all()}: a caller can assert every registered command carries
 * non-blank {@link ShellCommand#name()}, {@link ShellCommand#syntax()} and
 * {@link ShellCommand#help()}, the same invariant D-8 itself names.
 */
public final class CommandRegistry {

    private final Map<String, ShellCommand> commandsByName;

    public CommandRegistry(List<ShellCommand> commands) {
        this.commandsByName = commands.stream()
                .collect(Collectors.toUnmodifiableMap(ShellCommand::name, command -> command));
    }

    /** The command registered under {@code name} (no leading {@code /}), if any. */
    public Optional<ShellCommand> find(String name) {
        return Optional.ofNullable(commandsByName.get(name));
    }

    /** Every registered command, for a caller that needs to enumerate them (e.g. a registry test, {@code /help}). */
    public Collection<ShellCommand> all() {
        return commandsByName.values();
    }
}
