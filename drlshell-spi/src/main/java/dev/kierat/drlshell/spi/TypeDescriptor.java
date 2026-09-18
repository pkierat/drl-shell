package dev.kierat.drlshell.spi;

import java.util.List;

/**
 * One declared type's simple name and fields, in declaration order, and nothing else: no origin
 * (declared versus imported is bookkeeping above this boundary, never an engine fact) and no
 * class identity (two builds of the same declaration are not the same {@code Class}, so nothing
 * above this boundary may compare one).
 */
public record TypeDescriptor(String name, List<FieldDescriptor> fields) {

    public TypeDescriptor {
        fields = List.copyOf(fields);
    }
}
