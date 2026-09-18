package dev.kierat.drlshell.command;

import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Outcome.CommandAvailabilityMark;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.spi.Engine;

/**
 * {@code /help [<command>]}: the one command that has to read the registry it is itself a member
 * of.
 *
 * <p>Takes a {@link Supplier} rather than the registry directly, because the shell's constructor
 * builds this command as one element of the very list it passes to the registry's constructor -
 * so the registry does not exist yet at the point this command is built. The supplier is only
 * ever called from {@link #execute}, always after that constructor has returned.
 *
 * <p><b>{@code US-43}'s marking is answered from this shell's own {@link Engine} and {@link
 * Shell#hasLocalContent()}, never a second gate.</b> {@code --session} addressing already
 * resolves to a different session's own {@code Shell} - and therefore its own {@code
 * CommandRegistry}, built around its own {@code HelpCommand} instance - before {@code /help}
 * itself ever runs ({@code SessionRouter}), so "help can describe a session I am not currently
 * addressing" needs no code here at all: this instance only ever marks the session it was built
 * for. {@code CommandAvailability} is the identical evaluator {@code Shell}'s own dispatch gate
 * uses (T-3), so a marking here can never disagree with what actually happens when the command
 * is used.
 */
final class HelpCommand implements ShellCommand {

    private final Supplier<CommandRegistry> registry;
    private final Engine engine;
    private final Supplier<Boolean> hasLocalContent;
    private final Supplier<CommandAvailability.ModeContext> modeContext;

    HelpCommand(Shell shell) {
        this.registry = shell::commandRegistry;
        this.engine = shell.engine();
        this.hasLocalContent = shell::hasLocalContent;
        this.modeContext = shell::modeContext;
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

        // The first whitespace-delimited token only: "/help insert extra" has no defined shape
        // beyond that.
        int spaceIndex = trimmed.indexOf(' ');
        String name = spaceIndex == -1 ? trimmed : trimmed.substring(0, spaceIndex);
        return registry.get().find(name)
                .<Outcome>map(command -> {
                    CommandAvailability.Result availability =
                            CommandAvailability.evaluate(command, engine, hasLocalContent.get());
                    return new Outcome.CommandDetailed(command.name(), command.syntax(), command.help(),
                            command.example(), markOf(availability),
                            CommandAvailability.reasonFor(availability, modeContext.get()).orElse(null));
                })
                .orElseGet(() -> new Outcome.UnknownCommand(name, registry.get().suggest(name)));
    }

    private Outcome listAll() {
        List<Outcome.CommandSummary> commands = registry.get().all().stream()
                .map(command -> {
                    CommandAvailability.Result availability =
                            CommandAvailability.evaluate(command, engine, hasLocalContent.get());
                    return new Outcome.CommandSummary(command.topic(), command.name(), command.syntax(),
                            command.help(), markOf(availability),
                            CommandAvailability.reasonFor(availability, modeContext.get()).orElse(null));
                })
                .toList();
        return new Outcome.CommandsListed(commands);
    }

    private static CommandAvailabilityMark markOf(CommandAvailability.Result availability) {
        return switch (availability) {
            case CommandAvailability.Result.Available ignored -> CommandAvailabilityMark.AVAILABLE;
            case CommandAvailability.Result.Reduced ignored -> CommandAvailabilityMark.REDUCED;
            case CommandAvailability.Result.NeedsLocalContent ignored -> CommandAvailabilityMark.UNAVAILABLE;
            case CommandAvailability.Result.UnsupportedPrimitives ignored -> CommandAvailabilityMark.UNAVAILABLE;
        };
    }
}
