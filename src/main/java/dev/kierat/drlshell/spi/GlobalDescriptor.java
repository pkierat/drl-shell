package dev.kierat.drlshell.spi;

/**
 * One global's name and declared type's simple name - metadata only, no value. A global's
 * assigned value is read the same way a fact's fields are: already rendered, via the engine's own
 * read primitive, never as a live object a caller above this boundary would have to reflect on.
 *
 * <p>{@code C-22}'s stickiness - a global registration outlives the one resource that ever
 * declared it - is an {@link Engine} implementation's own concern; this descriptor says nothing
 * about whether a name is still reachable from newly submitted DRL, only that the engine currently
 * reports it.
 */
public record GlobalDescriptor(String name, String declaredType) {}
