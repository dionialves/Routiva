package br.com.scriptping.ipam;

import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.scheduling.ScheduledTask;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class IpamDiscoveryTask implements ScheduledTask {
    private static final Logger LOG = LoggerFactory.getLogger(IpamDiscoveryTask.class);

    private final HostRepository hosts;
    private final IpamInterfaceDiscovery discovery;

    IpamDiscoveryTask(HostRepository hosts, IpamInterfaceDiscovery discovery) {
        this.hosts = hosts;
        this.discovery = discovery;
    }

    @Override public String key() { return "ipam-host-discovery"; }

    @Override public String label() { return "Escanear IPs e VLANs dos hosts"; }

    @Override
    public Outcome execute(Map<String, String> parameters) throws InterruptedException {
        return scanAll(parameters, detail -> {});
    }

    @Override
    public Outcome execute(Map<String, String> parameters, Context context) throws InterruptedException {
        return scanAll(parameters, context.report());
    }

    private Outcome scanAll(Map<String, String> parameters, Consumer<Detail> report) throws InterruptedException {
        validate(parameters);
        var inventory = hosts.all();
        if (inventory.isEmpty()) return Outcome.completed("Nenhum host cadastrado para escanear.");

        int completed = 0;
        int fallback = 0;
        int inserted = 0;
        for (var host : inventory) {
            checkInterrupted();
            report.accept(new Detail(host.id(), host.visibleName(), "RUNNING", "Escaneando endereços IP e VLANs."));
            Detail detail;
            try {
                var result = discovery.scanScheduled(host.id());
                checkInterrupted();
                var imported = discovery.include(host.id(), result.rows(), result.vlanRead());
                completed++;
                inserted += imported.inserted();
                if (result.zabbixFallback()) fallback++;
                String source = result.zabbixFallback() ? "Zabbix" : "Equipamento";
                detail = new Detail(host.id(), host.visibleName(), "COMPLETED",
                    "%s · %d endereços encontrados, %d novos, %d removidos por regras."
                        .formatted(source, result.rows().size(), imported.inserted(), imported.removed()));
            } catch (RuntimeException ex) {
                checkInterrupted();
                LOG.warn("Falha no escaneamento IPAM agendado do host {}", host.id(), ex);
                String message = ex instanceof ResponseStatusException response && response.getReason() != null
                    ? response.getReason() : "Falha ao escanear ou importar os endereços no IPAM.";
                detail = new Detail(host.id(), host.visibleName(), "FAILED", message);
            }
            report.accept(detail);
        }
        if (completed == 0) {
            throw new IllegalStateException("Nenhum host foi escaneado com sucesso. Consulte os detalhes por host.");
        }
        int failed = inventory.size() - completed;
        return new Outcome(failed > 0, "%d hosts processados, %d via Zabbix, %d com falha e %d novos endereços."
            .formatted(inventory.size(), fallback, failed, inserted));
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
