package dev.kierat.drlshell.jdi.fixture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The fixture process starts, reports a real JDWP port, answers a socket
 * connection on it, and is gone once the harness closes it. Nothing here touches {@code
 * com.sun.jdi} - that is {@code JdiAttachment}'s, which this class exists to give a real process
 * to without plumbing of its own.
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
