package dev.kierat.drlshell.spi;

/**
 * One global's name, declared type's simple name, and current value - already rendered, never a
 * live object the caller would have to reflect on.
 *
 * <p>This descriptor says nothing about whether the name is still reachable from newly submitted
 * DRL, only that the engine currently reports it; deciding whether to show a row at all is the
 * caller's own concern.
 */
public record GlobalDescriptor(String name, String declaredType, String renderedValue) {}
