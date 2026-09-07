package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One declared type's simple name and fields, in declaration order - what {@code /types} and
 * {@code /facts}'s own type resolution need, and nothing else: no origin (declared versus
 * imported is {@code SnippetStore}'s own bookkeeping, a {@code cli}-side join, never an engine
 * fact) and no class identity ({@code C-6} - two builds of the same declaration are not the same
 * {@code Class}, so nothing above this boundary may compare one).
 *
 * <p>Mirrors {@code RuleBaseInspector.TypeAttributes} exactly.
 */
public record TypeDescriptor(String name, List<FieldDescriptor> fields) {

    public TypeDescriptor {
        fields = List.copyOf(fields);
    }
}
