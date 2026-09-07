package dev.kierat.drlshell.spi;

/**
 * One field of a {@link TypeDescriptor}: its name paired with its declared type's simple name
 * (e.g. {@code "String"}, {@code "int"}). No value - a declaration describes a shape, not an
 * instance; {@link FactSnapshot.Field} is the analogous pairing for a live fact's own reading.
 *
 * <p>Mirrors {@code RuleBaseInspector.FieldAttribute} exactly; the two will merge once the local
 * engine is the only caller left on the inspector's own shape.
 */
public record FieldDescriptor(String name, String type) {}
