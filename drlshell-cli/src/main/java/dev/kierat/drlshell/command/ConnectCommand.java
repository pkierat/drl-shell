package dev.kierat.drlshell.command;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;

/**
 * {@code US-58}: {@code /connect}'s own declaration, for {@link SessionCommand}'s reasons - and
 * with one behaviour of its own that {@code SessionRouter} cannot supply.
 *
 * <p><b>A bare {@code /connect} reaches here, and that is the point.</b> The router recognizes
 * {@code "/connect "} with an address after it; a {@code /connect} with nothing after it matches
 * nothing there and falls through to dispatch, where before this story it was answered "'/connect'
 * is not a recognized command" - the shell denying the existence of a command it ships. Now it
 * lands on {@link #execute} and gets {@link #USAGE}, which is also the string {@code SessionRouter}
 * itself answers with for a malformed {@code /connect}: one usage line, declared once.
 *
 * <p>{@link Scope#SHELL}: attaching mints a session, so it belongs to the shell rather than to any
 * one session, and an address is refused rather than ignored.
 */
public final class ConnectCommand implements ShellCommand {

    /** The one usage line, shared with {@code SessionRouter}'s own malformed-argument answers. */
    public static final String USAGE =
            "usage: /connect <address> --mode read-only|read-write [--alias <name>] [--connector <name>]";

    ConnectCommand(Shell shell) {
        // Declaration only - SessionRouter holds the registry and the connectors this needs.
    }

    @Override
    public String name() {
        return "connect";
    }

    @Override
    public String syntax() {
        return "/connect <address> --mode read-only|read-write [--alias <name>] [--connector <name>]";
    }

    @Override
    public String help() {
        return "Attach a new session to a rule engine running in another process.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/connect localhost:8000 --mode read-only --alias api";
    }

    @Override
    public Scope scope() {
        return Scope.SHELL;
    }

    @Override
    public Outcome execute(String arguments) {
        return new Outcome.NoOp(USAGE);
    }
}
