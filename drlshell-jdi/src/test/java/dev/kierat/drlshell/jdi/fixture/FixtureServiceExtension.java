package dev.kierat.drlshell.jdi.fixture;

import java.io.IOException;
import java.io.UncheckedIOException;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * {@code T-1}: starts one {@link FixtureServiceHandle} before each test method and stops it
 * after, resolving it as a test-method parameter - the same shape {@code @TempDir} already
 * establishes in this project's own test stack. Declared with {@code @ExtendWith} rather than
 * {@code @RegisterExtension}: no per-test configuration is needed, so nothing benefits from a
 * field.
 */
public final class FixtureServiceExtension implements BeforeEachCallback, AfterEachCallback, ParameterResolver {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(FixtureServiceExtension.class);
    private static final String KEY = "handle";

    @Override
    public void beforeEach(ExtensionContext context) {
        try {
            FixtureServiceHandle handle = FixtureServiceHandle.start();
            context.getStore(NAMESPACE).put(KEY, handle);
        } catch (IOException e) {
            throw new UncheckedIOException("could not start the JDI fixture service", e);
        }
    }

    @Override
    public void afterEach(ExtensionContext context) {
        FixtureServiceHandle handle = context.getStore(NAMESPACE).get(KEY, FixtureServiceHandle.class);
        if (handle != null) {
            handle.close();
        }
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext)
            throws ParameterResolutionException {
        return parameterContext.getParameter().getType() == FixtureServiceHandle.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext)
            throws ParameterResolutionException {
        return extensionContext.getStore(NAMESPACE).get(KEY, FixtureServiceHandle.class);
    }
}
