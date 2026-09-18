package dev.kierat.drlshell.spi;

import org.jspecify.annotations.Nullable;

/**
 * One rule's readable attributes - never a query (see {@link QueryDescriptor}). {@code
 * agendaGroup} is {@code null} whenever the rule declared none, never the engine's own default
 * literal, so a rule is never shown as though its author assigned a group they did not.
 *
 * <p>No snippet id and no source text: both are the command layer's own bookkeeping about what
 * the author typed, joined against this descriptor separately, not something an engine - local or
 * remote - can supply.
 */
public record RuleDescriptor(String name, int salience, @Nullable String agendaGroup,
        boolean noLoop, boolean lockOnActive, String dialect) {}
