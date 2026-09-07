package dev.kierat.drlshell.spi;

import org.jspecify.annotations.Nullable;

/**
 * One rule's readable attributes - never a query ({@code Q-4}'s vocabulary keeps the two
 * separate; see {@link QueryDescriptor}). {@code agendaGroup} is {@code null} whenever the rule
 * declared none, never the engine's own default literal, so a rule is never shown as though its
 * author assigned a group they did not.
 *
 * <p>No snippet id and no source text: both are {@code SnippetStore}'s own bookkeeping about what
 * the author typed, joined against this descriptor by the command layer ({@code D-19}), not
 * something an engine - local or remote - can supply.
 *
 * <p>Mirrors {@code RuleBaseInspector.RuleAttributes} exactly.
 */
public record RuleDescriptor(String name, int salience, @Nullable String agendaGroup,
        boolean noLoop, boolean lockOnActive, String dialect) {}
