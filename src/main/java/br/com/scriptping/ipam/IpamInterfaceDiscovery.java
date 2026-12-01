package br.com.scriptping.ipam;

import br.com.scriptping.equipment.EquipmentProvider.Connection;
import br.com.scriptping.hosts.HostConnections;
import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.ubiquiti.UbiquitiSsh;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class IpamInterfaceDiscovery {
    private static final IpPrefix IPV6_LINK_LOCAL = IpPrefix.parse("fe80::/10");
    private static final Logger LOG = LoggerFactory.getLogger(IpamInterfaceDiscovery.class);

    private final HostRepository hosts;
    private final HostConnections connections;
    private final UbiquitiSsh ssh;
    private final IpamAddressRepository addresses;
    private final TransactionTemplate transactions;
    private final Set<String> scanning = ConcurrentHashMap.newKeySet();

    IpamInterfaceDiscovery(HostRepository hosts, HostConnections connections, UbiquitiSsh ssh,
                           IpamAddressRepository addresses, TransactionTemplate transactions) {
        this.hosts = hosts;
        this.connections = connections;
        this.ssh = ssh;
        this.addresses = addresses;
        this.transactions = transactions;
    }

    record Result(List<IpamAddressRepository.Discovered> rows, boolean ipv6Read) {}

    Result scan(String hostId) {
        LOG.info("Descoberta de interfaces solicitada para o host {}", hostId);
        var saved = hosts.credentials(hostId);
        if (saved == null || !"MikroTik".equals(saved.manufacturer())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecione um host com autenticação MikroTik cadastrada.");
        }
        if (!scanning.add(hostId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma descoberta em andamento para este host.");
        }
        try {
            var target = hosts.target(hostId);
            Connection credentials;
            try {
                credentials = connections.requireSsh(target, saved);
            } catch (IllegalStateException ex) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Não foi possível ler a senha cadastrada. Confira a chave de proteção do app ou informe a senha novamente no host.", ex);
            }
            int port = credentials.port();
            var rows = new java.util.ArrayList<IpamAddressRepository.Discovered>();
            boolean ipv6Read;
            LOG.info("Descoberta IPAM do host {}: conectando via SSH na porta {}", hostId, port);
            try (var link = ssh.connect(target.ip(), credentials)) {
                LOG.info("Descoberta IPAM do host {}: SSH conectado, consultando endereços no RouterOS", hostId);
                var vlans = parseVlans(link.routerOsVlans());
                rows.addAll(parse(hostId, link.routerOsAddresses(false), vlans));
                ipv6Read = appendIpv6(hostId, link, rows, vlans);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Descoberta interrompida.", ex);
            } catch (Exception ex) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Falha ao ler os endereços ou VLANs via SSH na porta " + port + ". Verifique o acesso e as permissões do RouterOS.", ex);
            }
            LOG.info("Descoberta IPAM do host {} concluída: {} endereços encontrados", hostId, rows.size());
            return new Result(List.copyOf(rows), ipv6Read);
        } finally {
            scanning.remove(hostId);
        }
    }

    int include(String hostId, List<IpamAddressRepository.Discovered> rows) {
        return transactions.execute(status -> addresses.includeDiscovered(hostId, rows));
    }

    private static boolean appendIpv6(String hostId, UbiquitiSsh.Link link,
                                      List<IpamAddressRepository.Discovered> rows, Map<String, Integer> vlans) throws InterruptedException {
        try {
            rows.addAll(parse(hostId, link.routerOsAddresses(true), vlans));
            return true;
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            LOG.warn("IPv6 indisponível na descoberta do host {}. A prévia contém apenas IPv4.", hostId, ex);
            return false;
        }
    }

    private static List<String> replyRows(String output) {
        var lines = output.strip().lines().toList();
        if (lines.size() < 2 || !"IPAM-BEGIN".equals(lines.getFirst()) || !"IPAM-END".equals(lines.getLast())) {
            throw new IllegalArgumentException("Resposta incompleta do RouterOS.");
        }
        return lines.subList(1, lines.size() - 1);
    }

    private static Map<String, Integer> parseVlans(String output) {
        var vlans = new HashMap<String, Integer>();
        for (String line : replyRows(output)) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2 || fields[0].isBlank() || !fields[1].matches("[0-9]{1,4}")) {
                throw new IllegalArgumentException("VLAN inválida na resposta do RouterOS.");
            }
            int vid = Integer.parseInt(fields[1]);
            if (vid < 1 || vid > 4094 || vlans.putIfAbsent(fields[0], vid) != null) {
                throw new IllegalArgumentException("VLAN inválida na resposta do RouterOS.");
            }
        }
        return vlans;
    }

    static List<IpamAddressRepository.Discovered> parse(String hostId, String output, Map<String, Integer> vlans) {
        var addresses = new LinkedHashSet<IpamAddressRepository.Discovered>();
        for (String line : replyRows(output)) {
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2 || fields[1].isBlank() || fields[1].length() > 255
                || fields[1].codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Interface inválida na resposta do RouterOS.");
            }
            String[] cidr = fields[0].split("/", -1);
            if (cidr.length != 2 || !cidr[1].matches("[0-9]{1,3}")) {
                throw new IllegalArgumentException("Endereço sem prefixo válido na resposta do RouterOS.");
            }
            var address = IpPrefix.addressOf(cidr[0]);
            int length = Integer.parseInt(cidr[1]);
            if (length > address.bits()) throw new IllegalArgumentException("Prefixo inválido na resposta do RouterOS.");
            if (IPV6_LINK_LOCAL.contains(address)) continue;
            addresses.add(new IpamAddressRepository.Discovered(hostId, fields[1], address.addressText(address.network()), length, vlans.get(fields[1]), null, null));
        }
        return List.copyOf(addresses);
    }
}
