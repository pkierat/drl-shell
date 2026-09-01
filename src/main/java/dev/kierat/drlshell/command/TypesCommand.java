package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /types}: lists every declared and imported type.
 *
 * <p>Two sources, joined here rather than in either of them. A *declared* type is a
 * {@code RuleBaseInspector} read - the engine knows about it. An *imported* one is not: {@code
 * kie-api}'s {@code KiePackage} has no concept of an import, so it comes from {@code
 * SnippetStore}, and its fields are read reflectively through {@code FactCodec}, which holds
 * this project's whole reflection boundary.
 *
 * <p><b>Which imports appear.</b> Only a non-static, non-wildcard one: a static import
 * introduces a member rather than a type, and {@code import java.util.*} introduces no specific
 * type at all. Neither is something {@code /types} could name honestly, so neither is listed -
 * stated here rather than left to be inferred from what the code happens to do.
 *
 * <p>The imported type is resolved through the <em>session</em> classloader, never the
 * declared-type one: with no declared type in the session, the declared-type classloader's
 * supplier falls back to a classloader that cannot see the session classpath, and every
 * imported type would list no fields at all.
 *
 * <p>{@code TypeOrigin.IMPORTED} is a real enum value even for a session that could never
 * produce it (nothing importable yet) - declared from the start so imports could be added
 * later with no {@code Outcome} change.
 */
final class TypesCommand implements ShellCommand {

    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;
    private final FactCodec factCodec;
    private final Supplier<ClassLoader> sessionClassLoader;

    TypesCommand(Shell shell) {
        this.inspector = shell.ruleBaseInspector();
        this.snippetStore = shell.snippetStore();
        this.factCodec = shell.factCodec();
        this.sessionClassLoader = shell::sessionClassLoader;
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
            // No argument shape is defined yet - reported rather than guessed at, the same
            // narrow-grammar treatment given to any other unsupported shape.
            return new Outcome.NoOp("/types takes no argument yet");
        }

        List<Outcome.TypeSummary> types = new ArrayList<>(inspector.types().stream()
                .map(type -> new Outcome.TypeSummary(
                        type.name(),
                        type.fields().stream()
                                .map(field -> new Outcome.FieldSpec(field.name(), field.type()))
                                .toList(),
                        Outcome.TypeOrigin.DECLARED))
                .toList());
        types.addAll(importedTypes());
        return new Outcome.TypesListed(List.copyOf(types));
    }

    private List<Outcome.TypeSummary> importedTypes() {
        return snippetStore.activeByKind(SnippetKind.IMPORT).stream()
                .filter(Snippet.Import.class::isInstance)
                .map(Snippet.Import.class::cast)
                .filter(imported -> !imported.staticImport())
                .filter(imported -> !imported.definedName().equals("*"))
                .map(imported -> new Outcome.TypeSummary(
                        imported.definedName(),
                        factCodec.propertiesOf(imported.fullyQualifiedName(), sessionClassLoader.get())
                                .stream()
                                .map(field -> new Outcome.FieldSpec(field.name(), field.declaredType()))
                                .toList(),
                        Outcome.TypeOrigin.IMPORTED))
                .toList();
    }
}
