package dev.kierat.drlshell.command;

import java.util.Arrays;
import java.util.List;

import dev.kierat.drlshell.spi.OperationBoundary;

/**
 * {@code M25 T-5} (US-64, {@code d-value}): the candidate values for the two options whose
 * vocabulary lives in this package - read from the classes that already own each rendering
 * rather than restated here, so completion can never offer a spelling the command's own parser
 * would then refuse. {@code ShellCompleter}'s own value-source table (in the {@code shell}
 * package) is where these are wired to {@code --after=}/{@code --before=} and {@code --mode}.
 */
public final class OptionValues {

    private OptionValues() {
    }

    /**
     * The five {@link OperationBoundary.OperationType} constants, each rendered the way {@link
     * BoundaryFlag#describe} echoes it back - one spelling of {@code set-global}, never the other
     * two {@link BoundaryFlag#strip} also accepts.
     */
    public static List<String> operationTypeNames() {
        return Arrays.stream(OperationBoundary.OperationType.values())
                .map(BoundaryFlag::describeType)
                .toList();
    }

    /** {@code /connect}'s own two mode spellings, exactly as its {@code syntax()} states them. */
    public static List<String> modeValues() {
        return List.of("read-only", "read-write");
    }
}
