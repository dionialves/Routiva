package br.com.scriptping.ipam;

import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.hosts.ManagedHost;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.server.ResponseStatusException;

@Controller
class IpamInterfaceController {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(IpamInterfaceController.class);
    private final HostRepository hosts;
    private final IpamAddressRepository addresses;
    private final IpamRepository ipam;
    private final IpamInterfaceDiscovery discovery;
    private final IpamDiscoveryRules discoveryRules;
    private final DateTimeFormatter readDate;

    IpamInterfaceController(HostRepository hosts, IpamAddressRepository addresses, IpamRepository ipam,
                            IpamInterfaceDiscovery discovery, IpamDiscoveryRules discoveryRules,
                            @Value("${spring.jackson.time-zone:America/Sao_Paulo}") String zone) {
        this.hosts = hosts;
        this.addresses = addresses;
        this.ipam = ipam;
        this.discovery = discovery;
        this.discoveryRules = discoveryRules;
        this.readDate = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.of(zone));
    }

    @GetMapping("/ipam/interfaces")
    String legacyInterfaces() {
        return "redirect:/ipam/ipaddresses";
    }

    @GetMapping("/ipam/ipaddresses")
    String interfaces(Model model) {
        var inventory = hosts.all();
        model.addAttribute("hostsById", inventory.stream().collect(Collectors.toMap(ManagedHost::id, host -> host)));
        var sortedHosts = inventory.stream()
            .sorted(Comparator.comparing(ManagedHost::visibleName, String.CASE_INSENSITIVE_ORDER)).toList();
        model.addAttribute("editorHosts", sortedHosts);
        if (Boolean.TRUE.equals(model.asMap().get("isAdmin"))) {
            var credentials = hosts.credentials();
            model.addAttribute("scanHosts", sortedHosts.stream()
                .filter(host -> {
                    var saved = credentials.get(host.id());
                    return IpamInterfaceDiscovery.missingCredentials(saved) || IpamInterfaceDiscovery.supports(saved.manufacturer());
                })
                .toList());
        }
        addressRows(model);
        return "ipam-interfaces";
    }

    @GetMapping("/ipam/ipaddresses/rows")
    String addressRows(Model model) {
        model.addAttribute("discoveryPageSize", 50);
        if (!model.containsAttribute("hostsById")) {
            model.addAttribute("hostsById", hosts.all().stream().collect(Collectors.toMap(ManagedHost::id, host -> host)));
        }
        var vlans = ipam.vlans().stream().collect(Collectors.groupingBy(IpamRepository.Vlan::vid));
        var memberships = ipam.interfaceVlans().stream().collect(Collectors.groupingBy(IpamRepository.InterfaceVlan::key));
        var prefixes = ipam.prefixes(null).stream().map(prefix -> new PrefixMatch(prefix.id(), IpPrefix.parse(prefix.cidr())))
            .sorted(Comparator.comparingInt((PrefixMatch match) -> match.network().length()).reversed()).toList();
        var discovered = addresses.discovered();
        var assignments = discovered.stream().collect(Collectors.groupingBy(IpamAddressRepository.Discovered::address,
            Collectors.mapping(IpamInterfaceController::interfaceKey, Collectors.toSet())));
        var manual = addresses.entries(null).stream().collect(Collectors.toMap(
            entry -> IpPrefix.addressOf(entry.address()), entry -> entry));
        model.addAttribute("rows", discovered.stream().map(address -> {
            var ip = IpPrefix.addressOf(address.address());
            var prefix = prefixes.stream().filter(candidate -> candidate.network().contains(ip)).findFirst().orElse(null);
            var matches = address.vlanVid() == null ? List.<IpamRepository.Vlan>of()
                : vlans.getOrDefault(address.vlanVid(), List.of());
            var vlan = matches.size() == 1 ? matches.getFirst() : null;
            var manualEntry = manual.get(ip);
            boolean conflict = assignments.get(address.address()).size() > 1 || manualConflict(address, manualEntry);
            String readAt = address.lastReadAt() == null ? "—" : readDate.format(Instant.ofEpochMilli(address.lastReadAt()));
            var manualVlans = address.vlanVid() == null && address.manualId() == null ? memberships.getOrDefault(interfaceKey(address), List.of())
                : List.<IpamRepository.InterfaceVlan>of();
            return new AddressRow(address, prefix, vlan, manualVlans, vlanStatus(address.vlanVid(), matches), conflict, readAt);
        }).toList());
        return "ipam-fragments :: discoveryBody";
    }

    private static IpamRepository.InterfaceKey interfaceKey(IpamAddressRepository.Discovered address) {
        return new IpamRepository.InterfaceKey(address.hostId(), address.interfaceName());
    }

    private static boolean manualConflict(IpamAddressRepository.Discovered address, IpamAddressRepository.Entry manual) {
        return manual != null && ("RESERVED".equals(manual.status())
            || (manual.hostId() != null && !Objects.equals(address.hostId(), manual.hostId())));
    }

    private static String vlanStatus(Integer vid, List<IpamRepository.Vlan> matches) {
        if (vid == null) return "VLAN: não detectada";
        if (matches.isEmpty()) return "VLAN: sem cadastro";
        if (matches.size() > 1) return "VLAN: VID duplicado";
        return "VLAN: vinculada";
    }

    record PrefixMatch(long id, IpPrefix network) {
        public String cidr() { return network.canonical(); }
    }

    record AddressRow(IpamAddressRepository.Discovered address, PrefixMatch prefix, IpamRepository.Vlan vlan,
                      List<IpamRepository.InterfaceVlan> manualVlans, String vlanStatus, boolean conflict, String readAt) {
        public boolean vlanLinked() { return vlan != null || !manualVlans.isEmpty(); }
    }

    @PostMapping("/api/ipam/manual-interface-addresses")
    ResponseEntity<String> saveManual(@RequestParam(required = false) Long id, @RequestParam String cidr,
                                      @RequestParam String hostId, @RequestParam String interfaceName,
                                      @RequestParam(required = false) String vid,
                                      @RequestParam(required = false) Long prefixId) {
        try {
            if (!interfaceName.matches("[A-Za-z0-9_-]{1,255}")) {
                throw new IllegalArgumentException("A interface deve conter apenas letras, números, hífen ou sublinhado.");
            }
            Integer vlanVid = null;
            if (vid != null && !vid.isEmpty()) {
                if (!vid.matches("[0-9]{1,4}")) throw new IllegalArgumentException("Informe um VID entre 1 e 4094.");
                vlanVid = Integer.parseInt(vid);
                if (vlanVid < 1 || vlanVid > 4094) throw new IllegalArgumentException("Informe um VID entre 1 e 4094.");
            }
            String[] parts = cidr.strip().split("/", -1);
            if (parts.length != 2 || !parts[1].matches("[0-9]{1,3}")) {
                throw new IllegalArgumentException("Informe o endereço IP com a máscara, como 10.20.10.1/24.");
            }
            var ip = IpPrefix.addressOf(parts[0]);
            int length = Integer.parseInt(parts[1]);
            if (length > ip.bits()) throw new IllegalArgumentException("Máscara CIDR inválida.");
            if (prefixId != null) {
                var prefix = ipam.prefixes(null).stream().filter(candidate -> candidate.id() == prefixId).findFirst();
                if (prefix.isEmpty()) return ResponseEntity.status(404).body("Prefixo não encontrado.");
                if (!IpPrefix.parse(prefix.get().cidr()).contains(ip)) {
                    return ResponseEntity.badRequest().body("Informe um endereço IP dentro do prefixo selecionado.");
                }
            }
            hosts.require(hostId);
            var entry = new IpamAddressRepository.Discovered(hostId, interfaceName, ip.addressText(ip.network()),
                length, vlanVid, System.currentTimeMillis(), id);
            if (!addresses.saveManual(entry)) {
                return ResponseEntity.status(404).body("Cadastro manual não encontrado.");
            }
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ex.getMessage());
        } catch (ResponseStatusException ex) {
            return ResponseEntity.status(ex.getStatusCode()).body(ex.getReason());
        } catch (DataIntegrityViolationException ex) {
            return ResponseEntity.status(409).body("Já existe um cadastro manual para este IP na interface ou o host foi removido.");
        }
    }

    @DeleteMapping("/api/ipam/manual-interface-addresses/{id}")
    ResponseEntity<String> deleteManual(@PathVariable long id) {
        return addresses.deleteManual(id) ? ResponseEntity.noContent().build()
            : ResponseEntity.status(404).body("Cadastro manual não encontrado.");
    }

    @DeleteMapping("/api/ipam/interface-discovery/addresses")
    ResponseEntity<String> deleteDiscovered(@RequestParam String hostId, @RequestParam String interfaceName,
                                            @RequestParam String address, @RequestParam int prefixLength) {
        return addresses.deleteDiscovered(hostId, interfaceName, address, prefixLength)
            ? ResponseEntity.noContent().build()
            : ResponseEntity.status(404).body("Endereço escaneado não encontrado.");
    }

    record AddressSelection(Long manualId, String hostId, String interfaceName, String address, Integer prefixLength) {
        boolean valid() {
            return manualId != null ? manualId > 0 : hostId != null && !hostId.isBlank()
                && interfaceName != null && !interfaceName.isBlank() && address != null && !address.isBlank()
                && prefixLength != null && prefixLength >= 0 && prefixLength <= 128;
        }
    }

    @PostMapping("/api/ipam/interface-addresses/bulk-delete")
    @org.springframework.transaction.annotation.Transactional
    ResponseEntity<String> deleteSelected(@RequestBody List<AddressSelection> selected) {
        if (selected.isEmpty() || selected.size() > 50 || selected.stream().anyMatch(row -> row == null || !row.valid())) {
            return ResponseEntity.badRequest().body("Selecione de 1 a 50 endereços válidos.");
        }
        for (var row : selected) {
            if (row.manualId() != null) {
                addresses.deleteManual(row.manualId());
            } else {
                addresses.deleteDiscovered(row.hostId(), row.interfaceName(), row.address(), row.prefixLength());
            }
        }
        return ResponseEntity.noContent().build();
    }

    private static final String PENDING_SCAN = IpamInterfaceController.class.getName() + ".pending";
    private record PendingScan(String token, String hostId, Instant expires, IpamInterfaceDiscovery.Result result,
                               boolean cleanupOnly) {}
    record ScanRow(String cidr, String interfaceName, Integer vid) {}
    record ScanPreview(String token, List<ScanRow> rows, boolean ipv6Read, boolean zabbixFallback, boolean vlanRead,
                       boolean cleanupOnly, List<String> physicalPorts) {}
    record Inclusion(String token, List<Integer> selected) {}

    record RulesUpdate(Long revision, List<IpamDiscoveryRules.Rule> rules) {}

    @GetMapping("/api/ipam/interface-discovery/rules")
    ResponseEntity<IpamDiscoveryRules.Configuration> discoveryRules() {
        return ResponseEntity.ok(discoveryRules.configuration());
    }

    @PutMapping("/api/ipam/interface-discovery/rules")
    ResponseEntity<?> saveDiscoveryRules(@RequestBody RulesUpdate update, HttpSession session) {
        if (update.revision() == null || update.rules() == null) {
            return ResponseEntity.badRequest().body("Informe a configuração completa das regras.");
        }
        var rules = new LinkedHashSet<IpamDiscoveryRules.Rule>();
        for (var rule : update.rules()) {
            if (rule == null || rule.operator() == null || rule.value() == null || rule.value().isBlank()
                || rule.value().length() > 255 || rule.value().indexOf(0) >= 0) {
                return ResponseEntity.badRequest().body("Informe um operador e um valor de até 255 caracteres.");
            }
            try {
                if (!rules.add(rule.normalized())) {
                    return ResponseEntity.badRequest().body("Há regras duplicadas na configuração.");
                }
            } catch (IllegalArgumentException invalidRule) {
                return ResponseEntity.badRequest().body(invalidRule.getMessage());
            }
        }
        if (!discoveryRules.save(update.revision(), List.copyOf(rules))) {
            return ResponseEntity.status(409).body("A configuração foi alterada em outra sessão. Reabra o modal para carregar a versão atual.");
        }
        session.removeAttribute(PENDING_SCAN);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/ipam/interface-discovery")
    ResponseEntity<?> scan(@RequestParam String hostId, HttpSession session) {
        try {
            var result = discovery.scan(hostId);
            String token = UUID.randomUUID().toString();
            boolean cleanupOnly = result.rows().isEmpty() && discovery.hasRemovableRecords(hostId, result);
            session.setAttribute(PENDING_SCAN, new PendingScan(token, hostId, Instant.now().plusSeconds(600),
                result, cleanupOnly));
            return ResponseEntity.ok(new ScanPreview(token, result.rows().stream()
                .map(row -> new ScanRow(row.cidr(), row.interfaceName(), row.vlanVid())).toList(),
                result.ipv6Read(), result.zabbixFallback(), result.vlanRead(), cleanupOnly, result.physicalPorts()));
        } catch (ResponseStatusException ex) {
            LOG.warn("Falha na descoberta de interfaces do host {}", hostId, ex);
            return ResponseEntity.status(ex.getStatusCode()).body(ex.getReason());
        } catch (RuntimeException ex) {
            LOG.error("Erro ao executar a descoberta de interfaces do host {}", hostId, ex);
            return ResponseEntity.internalServerError().body("Não foi possível concluir o escaneamento.");
        }
    }

    @PostMapping("/api/ipam/interface-discovery/include")
    ResponseEntity<?> include(@RequestBody Inclusion inclusion, HttpSession session) {
        if (!(session.getAttribute(PENDING_SCAN) instanceof PendingScan scan)
            || !scan.token().equals(inclusion.token()) || !scan.expires().isAfter(Instant.now())) {
            return ResponseEntity.status(409).body("O escaneamento expirou ou foi substituído. Escaneie o host novamente.");
        }
        if (inclusion.selected() == null || (inclusion.selected().isEmpty() && !scan.cleanupOnly()) || inclusion.selected().stream()
            .anyMatch(index -> index == null || index < 0 || index >= scan.result().rows().size())) {
            return ResponseEntity.badRequest().body("Selecione pelo menos um endereço válido do escaneamento.");
        }
        try {
            var selected = inclusion.selected().stream().distinct().sorted().map(scan.result().rows()::get).toList();
            return ResponseEntity.ok(discovery.include(scan.hostId(), selected, scan.result()));
        } catch (ResponseStatusException ex) {
            return ResponseEntity.status(ex.getStatusCode()).body(ex.getReason());
        } catch (RuntimeException ex) {
            LOG.error("Erro ao incluir os endereços do host {}", scan.hostId(), ex);
            return ResponseEntity.internalServerError().body("Não foi possível incluir os endereços no IPAM.");
        }
    }
}
