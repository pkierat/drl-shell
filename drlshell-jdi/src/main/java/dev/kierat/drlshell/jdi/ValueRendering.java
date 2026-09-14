package dev.kierat.drlshell.jdi;

import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;

/**
 * The same quoting/{@code null} rule {@code drlshell-engine}'s own {@code ValueText.renderValue}
 * uses, reproduced here rather than shared across the module boundary this project keeps
 * decoupled on purpose ({@code drlshell-jdi} depends on nothing from {@code
 * drlshell-engine}). Every primitive and {@code String} renders structurally - {@link
 * PrimitiveValue}'s and {@link StringReference}'s own values are already local once fetched, no
 * invocation needed - and only a genuine object value falls back to invoking {@code toString()}.
 */
final class ValueRendering {

    private ValueRendering() {
    }

    static String render(Value value, ThreadReference thread) {
        if (value == null) {
            return "null";
        }
        if (value instanceof StringReference stringReference) {
            return quote(stringReference.value());
        }
        if (value instanceof PrimitiveValue primitiveValue) {
            return primitiveValue.toString();
        }
        if (value instanceof ObjectReference objectReference) {
            Value toString = JdiInvoke.invokeNoArg(objectReference, thread, "toString");
            return toString instanceof StringReference stringReference ? stringReference.value()
                    : String.valueOf(toString);
        }
        return String.valueOf(value);
    }

    /**
     * {@code M21} / {@code T-7}: the frozen read's own counterpart to {@link #render} - callable
     * with no thread because nothing here invokes anything, which is also its limit. {@code
     * null}/{@code String}/primitive values render identically either way; a genuine object value
     * cannot render its own {@code toString()} while the target is frozen ({@code d-nowrites}:
     * there is no "suspend it and ask" mode), so it is refused rather than silently rendered as
     * something else.
     */
    static String renderStructural(Value value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof StringReference stringReference) {
            return quote(stringReference.value());
        }
        if (value instanceof PrimitiveValue primitiveValue) {
            return primitiveValue.toString();
        }
        throw new IllegalStateException("cannot render " + value + " without invoking toString(), and the "
                + "target is frozen for a consistency read");
    }

    private static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
