package dev.kierat.drlshell.fixtures;

/**
 * A builder-built fact in the shape Lombok's {@code @Builder} generates: no accessible
 * constructor, no setters, fluent builder methods named after the fields.
 */
public final class Invoice {

    private final String ref;
    private final long cents;

    private Invoice(Builder builder) {
        this.ref = builder.ref;
        this.cents = builder.cents;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getRef() {
        return ref;
    }

    public long getCents() {
        return cents;
    }

    @Override
    public String toString() {
        return "Invoice[ref=" + ref + ", cents=" + cents + "]";
    }

    public static final class Builder {
        private String ref;
        private long cents;

        public Builder ref(String value) {
            this.ref = value;
            return this;
        }

        public Builder cents(long value) {
            this.cents = value;
            return this;
        }

        public Invoice build() {
            return new Invoice(this);
        }
    }
}
