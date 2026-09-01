package dev.kierat.drlshell.command;

import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code /help [<command>]}: the one command that has to read the registry it is itself a
 * member of.
 *
 * <p>Takes a {@link Supplier} rather than a {@link CommandRegistry} directly: {@code Shell}'s
 * constructor builds this command as one element of the very list it passes to {@code
 * CommandRegistry}'s own constructor, so the registry does not exist yet at the point this
 * command is constructed. Resolved the same way {@code QueryCommand}/{@code DeleteCommand}/
 * {@code UpdateCommand} already receive {@code this::primeAgendaIfSafe} - a reference to
 * {@code Shell} bound now, read later, well after construction completes. {@link
 * Supplier#get()} is only ever called from {@link #execute}, always after {@code Shell}'s
 * constructor has returned.
 */
final class HelpCommand implements ShellCommand {

    private final Supplier<CommandRegistry> registry;

    HelpCommand(Shell shell) {
        this.registry = shell::commandRegistry;
    }

    @Override
    public String name() {
        return "help";
    }

    @Override
    public String syntax() {
        return "/help [<command>]";
    }

    @Override
    public String help() {
        return "List every command, or show one command's full syntax and an example.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/help insert";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return listAll();
        }

        // The first whitespace-delimited token only - "/help insert extra" has no defined
        // shape beyond that.
        int spaceIndex = trimmed.indexOf(' ');
        String name = spaceIndex == -1 ? trimmed : trimmed.substring(0, spaceIndex);
        return registry.get().find(name)
                .<Outcome>map(command -> new Outcome.CommandDetailed(
                        command.name(), command.syntax(), command.help(), command.example()))
                .orElseGet(() -> new Outcome.UnknownCommand(name, registry.get().suggest(name)));
    }

    private Outcome listAll() {
        List<Outcome.CommandSummary> commands = registry.get().all().stream()
                .map(command -> new Outcome.CommandSummary(
                        command.topic(), command.name(), command.syntax(), command.help()))
                .toList();
        return new Outcome.CommandsListed(commands);
    }
}
