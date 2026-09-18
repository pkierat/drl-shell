package dev.kierat.drlshell.spi;

/**
 * What a fact is addressed by, across an {@link Engine}: an id in the shell's own {@code $N}
 * space, paired with the engine generation it was issued against. Never a live handle.
 *
 * <p>{@code engineGeneration} is what turns a stale reference into a data question rather than a
 * thrown surprise: a session that has since been rebuilt, or a remote engine that has restarted,
 * is recognized by comparing generations rather than by a failed lookup.
 */
public record FactRef(int id, long engineGeneration) {}
