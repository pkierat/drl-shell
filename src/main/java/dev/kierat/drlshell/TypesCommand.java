package dev.kierat.drlshell;

import java.util.List;

import dev.kierat.drlshell.engine.RuleBaseInspector;

/**
 * {@code /types} (US-28): the registry's tenth entry. Needs no {@code SnippetStore} join
 * (`D-19`) — a declared type's fields and origin are entirely a {@code RuleBaseInspector}
 * read; there is no snippet-id column to add.
 */
final class TypesCommand implements ShellCommand {

    private final RuleBaseInspector inspector;

    TypesCommand(RuleBaseInspector inspector) {
        this.inspector = inspector;
    }

    @Override
    public String name() {
        return "types";
    }

    @Override
    public String syntax() {
        return "/types";
    }

    @Override
    public String help() {
        return "List every declared type, with its fields and origin.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/types";
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (!trimmed.isEmpty()) {
            // US-28's own scope cut: no argument shape is defined yet — reported rather
            // than guessed at (P-10), the same narrow-grammar treatment every earlier
            // command in this milestone gives an unsupported shape.
            return new Outcome.NoOp("/types takes no argument yet");
        }

        List<Outcome.TypeSummary> types = inspector.types().stream()
                .map(type -> new Outcome.TypeSummary(
                        type.name(),
                        type.fields().stream()
                                .map(field -> new Outcome.FieldSpec(field.name(), field.type()))
                                .toList(),
                        Outcome.TypeOrigin.DECLARED))
                .toList();
        return new Outcome.TypesListed(types);
    }
}
