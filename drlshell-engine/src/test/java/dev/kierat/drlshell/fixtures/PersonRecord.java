package dev.kierat.drlshell.fixtures;

/**
 * An immutable record fact: canonical constructor, accessors without the {@code get-} prefix,
 * no setters. Exists to pin the claim that Drools matches records with no configuration.
 */
public record PersonRecord(String name, int age) {}
