package br.com.scriptping.swos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SwosHttpTests {
    @Test
    void prefersCurrentManagementAddressAndDecodesManagementVlan() throws IOException {
        var fields = SwosHttp.parseObject("{cip:0x3c000d0a,ip:0x0158090a,avln:0x0259,id:'53574f53'}");
        assertEquals(new SwosHttp.Management("10.13.0.60", 601), SwosHttp.parseManagement(fields));
    }

    @Test
    void usesStaticAddressWhenCurrentAddressIsUnavailable() throws IOException {
        var fields = SwosHttp.parseObject("{cip:0x00,ip:0x0158a8c0,avln:0x00}");
        assertEquals(new SwosHttp.Management("192.168.88.1", null), SwosHttp.parseManagement(fields));
    }

    @Test
    void decodesPhysicalPortNamesAndRejectsUnexpectedResponses() throws IOException {
        var fields = SwosHttp.parseObject("{en:0x03,nm:['506f727431','5346502b31']}");
        assertEquals(List.of("Port1", "SFP+1"), SwosHttp.parseInterfaces(fields));
        assertThrows(IOException.class, () -> SwosHttp.parseObject("<html>Login</html>"));
        assertThrows(IOException.class, () -> SwosHttp.parseInterfaces(SwosHttp.parseObject("{nm:['invalid']}")));
    }
}
