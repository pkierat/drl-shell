package dev.kierat.drlshell.fixtures;

import java.util.Objects;

/** A record whose compact constructor validates, so construction can fail on a bad value. */
public record Money(String currency, long minorUnits) {

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (minorUnits < 0) {
            throw new IllegalArgumentException("minorUnits must not be negative: " + minorUnits);
        }
    }
}
