package dev.kierat.drlshell.spi;

/**
 * What a fact is addressed by, across an {@link Engine}: an id in the shell's own {@code $N}
 * space, paired with the session generation it was issued against. Never a live handle - {@code
 * kie-api}'s {@code FactHandle} does not cross this boundary at all ({@code Q-4}).
 *
 * <p>{@code sessionGeneration} is what turns a stale reference into a data question rather than a
 * thrown surprise. Locally, a {@code declare} redefinition or an agenda-group session swap can
 * make an old handle unreadable ({@code C-13}, {@code C-21}); across a connector, the remote
 * engine can simply have restarted. Both are the same failure shape from a caller's perspective -
 * "this reference no longer names anything" - and a {@link FactRef} carrying the generation it was
 * minted under is what lets an {@link Engine} recognize either one without special-casing which
 * transport produced it.
 */
public record FactRef(int id, long sessionGeneration) {}
