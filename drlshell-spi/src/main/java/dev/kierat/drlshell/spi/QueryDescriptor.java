package dev.kierat.drlshell.spi;

/**
 * One query's name. Deliberately thin: nothing above this boundary reads a query's parameter
 * shape today, so adding it here now would be a shape invented for a caller that does not exist.
 */
public record QueryDescriptor(String name) {}
