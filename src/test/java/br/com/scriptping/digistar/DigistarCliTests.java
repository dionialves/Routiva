package br.com.scriptping.digistar;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DigistarCliTests {
    @Test
    void readsTheOltTableFromAnInteractiveSshTerminal() throws Exception {
        var session = mock(Session.class);
        var channel = mock(ChannelShell.class);
        var greeting = bytes("\u001b]0;Digistar\u0007\u001b[32mOLT-01-141>\u001b[0m ");
        var reply = bytes("OLT-01-141>interface show\r\n"
            + "  Address          VLAN  MAC                Type\r\n"
            + "  192.168.10.1/24        40:bf:17:30:06:cc  out-of-band\r\n"
            + "  10.20.12.45/24   604   40:bf:17:30:06:cd  in-band\r\n"
            + "\u001b[32mOLT-01-141>\u001b[0m ");
        var output = new ByteArrayOutputStream();
        var input = new InputStream() {
            private ByteArrayInputStream active() { return output.size() == 0 ? greeting : reply; }
            @Override public int available() { return active().available(); }
            @Override public int read() { return active().read(); }
            @Override public int read(byte[] buffer, int offset, int length) { return active().read(buffer, offset, length); }
        };
        when(session.openChannel("shell")).thenReturn(channel);
        when(channel.getInputStream()).thenReturn(input);
        when(channel.getOutputStream()).thenReturn(output);
        assertThat(DigistarCli.interfaces(session)).contains("10.20.12.45/24   604").endsWith("OLT-01-141> ");
        assertThat(output.toString(StandardCharsets.UTF_8)).isEqualTo("interface show\r");
        verify(channel).disconnect();
    }

    @Test
    void reportsWhenAnAuthenticatedShellNeverReturnsItsPrompt() throws Exception {
        var session = mock(Session.class);
        var channel = mock(ChannelShell.class);
        when(session.openChannel("shell")).thenReturn(channel);
        when(channel.getInputStream()).thenReturn(bytes("Acesso SSH iniciado\r\n"));
        when(channel.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        when(channel.isClosed()).thenReturn(true);
        assertThatThrownBy(() -> DigistarCli.interfaces(session))
            .isInstanceOf(DigistarCli.InterfaceReadException.class)
            .hasMessageContaining("SSH autenticado").hasMessageContaining("prompt inicial");
        verify(channel).disconnect();
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
