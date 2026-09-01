package dev.kierat.drlshell;

/**
 * {@code --format}: which of the two {@code Outcome} renderings a driver uses. {@code TEXT} is
 * every mode's default, so every pre-existing {@code InteractiveDriver}/{@code ScriptDriver}
 * constructor call, in production and in tests, keeps meaning exactly what it always meant.
 */
enum OutputFormat {
    TEXT,
    JSON
}
