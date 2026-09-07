package dev.kierat.drlshell.spi;

/**
 * One query's name - the metadata half of {@code Q-4}'s "list rules, queries and globals"
 * primitive. Deliberately thin: nothing above this boundary reads a query's parameter shape today
 * ({@code QueryRunner} derives that from the author's own DRL text via the parser it keeps below
 * this boundary, per the M16 plan's own traps section), so adding it here now would be a shape
 * invented for a caller that does not exist.
 */
public record QueryDescriptor(String name) {}
