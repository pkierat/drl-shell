package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FactCodec;

/**
 * {@code /types} (US-28): the registry's tenth entry.
 *
 * <p>Two sources, joined here rather than in either of them (D-19). A *declared* type is a
 * {@code RuleBaseInspector} read — the engine knows about it. An *imported* one is not: {@code
 * kie-api}'s {@code KiePackage} has no concept of an import, so it comes from {@code
 * SnippetStore}, and its fields are read reflectively through {@code FactCodec}, which holds
 * this project's whole reflection boundary (P-14).
 *
 * <p><b>Which imports appear.</b> Only a non-static, non-wildcard one: a static import
 * introduces a member rather than a type, and {@code import java.util.*} introduces no specific
 * type at all. Neither is something {@code /types} could name honestly, so neither is listed —
 * stated here rather than left to be inferred from what the code happens to do.
 *
 * <p>The imported type is resolved through the <em>session</em> classloader (D-11), never the
 * declared-type one (D-15) — the distinction this project has corrected itself on twice, and
 * which bites here as silently as ever: with no declared type in the session, D-15's supplier
 * falls back to a classloader that cannot see the session classpath, and every imported type
 * would list no fields at all.
 *
 * <p>Until US-06 shipped, every row was {@code DECLARED} and {@code TypeOrigin.IMPORTED} was
 * unreachable — US-28 declared it anyway so that this addition needed no {@code Outcome} change,
 * and it did not.
 */
final class TypesCommand implements ShellCommand {

    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;
    private final FactCodec factCodec;
    private final Supplier<ClassLoader> sessionClassLoader;

    TypesCommand(RuleBaseInspector inspector, SnippetStore snippetStore, FactCodec factCodec,
            Supplier<ClassLoader> sessionClassLoader) {
        this.inspector = inspector;
        this.snippetStore = snippetStore;
        this.factCodec = factCodec;
        this.sessionClassLoader = sessionClassLoader;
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
