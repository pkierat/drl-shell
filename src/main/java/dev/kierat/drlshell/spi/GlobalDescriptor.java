package dev.kierat.drlshell.spi;

/**
 * One global's name, declared type's simple name, and current value - already rendered, the same
 * "never a live object a caller above this boundary would have to reflect on" discipline every
 * other read primitive in this package follows.
 *
 * <p>{@code C-22}'s stickiness - a global registration outlives the one resource that ever
 * declared it - is an {@link Engine} implementation's own concern; this descriptor says nothing
 * about whether a name is still reachable from newly submitted DRL, only that the engine currently
 * reports it. {@code GlobalsCommand}'s own cross-check against {@code SnippetStore} is what
 * decides whether a row is shown at all.
 */
public record GlobalDescriptor(String name, String declaredType, String renderedValue) {}
