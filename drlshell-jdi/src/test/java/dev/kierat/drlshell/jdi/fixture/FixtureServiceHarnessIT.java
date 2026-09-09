package dev.kierat.drlshell.jdi.fixture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code T-1}'s own test: the fixture process starts, reports a real JDWP port, answers a socket
 * connection on it, and is gone once the harness closes it. Nothing here touches {@code
 * com.sun.jdi} yet - that arrives with {@code T-2}'s attachment, which is what this class exists
 * to make possible without its own process plumbing.
 */
@ExtendWith(FixtureServiceExtension.class)
class FixtureServiceHarnessIT {

    @Test
    void theFixtureProcessStartsAndReportsAPort(FixtureServiceHandle handle) throws IOException {
        assertThat(handle.isAlive()).isTrue();
        assertThat(handle.port()).isPositive();

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", handle.port()), 2000);
            assertThat(socket.isConnected()).isTrue();
        }
    }

    @Test
    void theProcessIsGoneAfterTheHandleIsClosed(FixtureServiceHandle handle) {
        long pid = handle.pid();
        handle.close();

        assertThat(handle.isAlive()).isFalse();
        assertThat(ProcessHandle.of(pid)).isEmpty();
    }
}
