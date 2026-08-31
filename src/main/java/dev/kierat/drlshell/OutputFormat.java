package dev.kierat.drlshell;

/**
 * {@code --format} (US-35a): which of the two {@code Outcome} renderings a driver uses.
 * {@code TEXT} is every mode's default and the only value that existed before this story —
 * every pre-existing {@code InteractiveDriver}/{@code ScriptDriver} constructor call, in
 * production and in tests, keeps meaning exactly what it always meant (P-11).
 */
enum OutputFormat {
    TEXT,
    JSON
}
