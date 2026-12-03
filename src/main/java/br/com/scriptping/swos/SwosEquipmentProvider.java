package br.com.scriptping.swos;

import br.com.scriptping.equipment.EquipmentProvider;
import br.com.scriptping.zabbix.Host;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class SwosEquipmentProvider implements EquipmentProvider {
    private final SwosHttp http;

    public SwosEquipmentProvider(SwosHttp http) {
        this.http = http;
    }

    @Override public String manufacturer() { return SwosHttp.MANUFACTURER; }
    @Override public Set<String> capabilities() { return Set.of(); }

    @Override
    public void testConnection(Host host, Connection connection) {
        try {
            http.management(host.ip(), connection);
        } catch (IOException ex) {
            throw new IllegalStateException("Falha na conexão HTTP com o SwOS.", ex);
        }
    }

    @Override
    public Snapshot read(Host host, String section, String selectedInterface) {
        throw new UnsupportedOperationException("As portas do SwOS são consultadas pelo escaneamento do IPAM.");
    }
}
