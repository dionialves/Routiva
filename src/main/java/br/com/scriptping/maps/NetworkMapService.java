package br.com.scriptping.maps;

import br.com.scriptping.zabbix.Host;
import br.com.scriptping.zabbix.ZabbixClient;
import br.com.scriptping.zabbix.ZabbixService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static br.com.scriptping.maps.NetworkMapModels.*;

@Service
public class NetworkMapService {
    private final NetworkMapRepository repository;
    private final ObjectMapper json;
    private final ZabbixService inventory;
    private final ZabbixClient zabbix;

    public NetworkMapService(NetworkMapRepository repository, ObjectMapper json, ZabbixService inventory, ZabbixClient zabbix) {
        this.repository = repository;
        this.json = json;
        this.inventory = inventory;
        this.zabbix = zabbix;
    }

    @Transactional(readOnly = true)
    public List<Saved> maps() {
        return repository.findAllOrdered().stream().map(entity -> {
            try {
                return new Saved(entity.id(), entity.revision(), json.readValue(entity.layout(), Layout.class),
                    entity.updatedAt());
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    private boolean mappedInterfaceIsPon(Node node, String hostId, String name, Map<String, Node> nodes) {
        if (node.groupId() != null && node.linkInterfaces() != null)
            return node.linkInterfaces().stream().anyMatch(entry -> hostId.equals(entry.hostId())
                && name.equals(entry.name()) && "pon".equals(entry.connector()));
        var element = hostId.equals(node.hostId()) ? node : nodes.values().stream()
            .filter(candidate -> hostId.equals(candidate.hostId())).findFirst().orElse(null);
        return element != null && !Boolean.FALSE.equals(element.interfacesEnabled())
            && element.ports().stream().anyMatch(port -> name.equals(port.name()) && "pon".equals(port.connector()));
    }

    private boolean connectionHostMatches(Node node, String hostId) {
        if (hostId == null || hostId.isBlank()) return false;
        if (node.hostId() != null) return Objects.equals(node.hostId(), hostId);
        return node.groupId() != null && inventory.hosts().stream()
            .anyMatch(host -> hostId.equals(host.id()) && host.groups().stream()
                .anyMatch(group -> node.groupId().equals(group.id())));
    }

    public List<Host> inventoryHosts() { return inventory.hosts(); }

    public List<Host.Group> groups() {
        return inventory.hosts().stream().flatMap(host -> host.groups().stream()).distinct()
            .sorted(Comparator.comparing(Host.Group::name)).toList();
    }

    public List<HostOption> hosts() {
        return inventory.hosts().stream().map(h -> new HostOption(h.id(), h.name(), h.ip(), h.groups()))
            .sorted(Comparator.comparing(HostOption::name)).toList();
    }

    public List<HostState> status(Set<String> groups) {
        return states(new Targets(groups, Set.of()));
    }

    public List<HostState> states(Targets targets) {
        if (targets.groups() == null || targets.hosts() == null) throw invalid();
        var hosts = inventory.hosts().stream()
            .filter(h -> targets.hosts().contains(h.id()) || h.groups().stream().anyMatch(g -> targets.groups().contains(g.id()))).toList();
        try {
            var problems = zabbix.activeIncidents(hosts.stream().map(Host::id).toList());
            return hosts.stream().map(h -> new HostState(h.id(), h.name(), h.groups(), problems.get(h.id()))).toList();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Zabbix indisponível", e);
        }
    }

    public List<HostState> summaries(Targets targets) {
        if (targets.groups() == null || targets.hosts() == null) throw invalid();
        var hostIds = inventory.hosts().stream()
            .filter(h -> targets.hosts().contains(h.id())
                || h.groups().stream().anyMatch(g -> targets.groups().contains(g.id())))
            .map(Host::id).collect(java.util.stream.Collectors.toSet());
        if (hostIds.isEmpty()) return List.of();
        try {
            var hosts = zabbix.mapHosts(Set.of(), hostIds).stream()
                .filter(h -> hostIds.contains(h.id())).toList();
            var problems = zabbix.activeIncidents(hosts.stream().map(ZabbixClient.MapHost::id).toList(), true);
            return hosts.stream().map(h -> new HostState(h.id(), h.name(), h.groups(),
                problems.get(h.id()), h.monitoring())).toList();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Zabbix indisponível", e);
        }
    }

    @Transactional(rollbackFor = JsonProcessingException.class)
    public Saved save(Saved input) throws JsonProcessingException {
        var layout = input.layout();
        if (layout == null || layout.name() == null || layout.name().isBlank() || layout.name().length() > 120
            || layout.nodes() == null || layout.links() == null
            || layout.minimumSeverity() < 0 || layout.minimumSeverity() > 5) throw invalid();
        var camera = layout.camera();
        if (camera != null && (!Double.isFinite(camera.x()) || !Double.isFinite(camera.y())
            || !Double.isFinite(camera.scale()) || camera.scale() <= 0 || camera.scale() > 3)) throw invalid();
        var hierarchy = repository.lockHierarchy();
        var ids = new HashSet<String>();
        for (var node : layout.nodes()) {
            if (node == null || node.id() == null || node.id().isBlank() || !ids.add(node.id())
                || (node.groupId() != null && node.hostId() != null)
                || (node.subMapId() != null && (node.groupId() == null || node.groupId().isBlank()
                    || node.subMapId().equals(input.id()) || repository.findById(node.subMapId()).isEmpty()))
                || (node.color() != null && !node.color().matches("#[0-9a-fA-F]{6}"))
                || (node.switchColor() != null && !node.switchColor().matches("#[0-9a-fA-F]{6}"))
                || !Double.isFinite(node.rotation()) || node.rotation() < 0 || node.rotation() >= 360
                || !Double.isFinite(node.origin().scale()) || node.origin().scale() < .25 || node.origin().scale() > 3
                || !Double.isFinite(node.scale()) || node.scale() < .25 || node.scale() > 3
                || node.name() == null) throw invalid();
        }
        validateHierarchy(input, hierarchy);
        var nodes = layout.nodes().stream().collect(java.util.stream.Collectors.toMap(Node::id, n -> n));
        for (var node : layout.nodes()) {
            if (!Set.of("circle", "switch", "radio", "sector-radio", "telecom-site", "cloud", "tower-server", "vm-server", "battery", "pop").contains(node.icon())) throw invalid();
            if ("telecom-site".equals(node.icon()) && (node.groupId() == null || node.groupId().isBlank()
                || (node.hostId() != null && !node.hostId().isBlank()))) throw invalid();
            if (Set.of("radio", "sector-radio").contains(node.icon()) && (node.hostId() == null || node.hostId().isBlank()
                || node.ports().size() > 4 || node.slots().stream().anyMatch(java.util.Objects::isNull)
                || node.slots().stream().mapToLong(Slot::count).sum() > 4)) throw invalid();
            var capacities = Map.of("electrical", "rj45", "sfp1g", "sfp", "sfp10g", "sfp", "sfp40g", "qsfp", "sfp100g", "qsfp");
            var connectors = Map.ofEntries(Map.entry("electrical", "rj45"), Map.entry("sfp", "sfp"), Map.entry("sfpplus", "sfp"), Map.entry("sfp28", "sfp"), Map.entry("qsfpplus", "qsfp"), Map.entry("sfp56", "sfp"), Map.entry("qsfp28", "qsfp"), Map.entry("qsfp56", "qsfp"), Map.entry("qsfpdd", "qsfp"), Map.entry("qsfpdd800", "qsfp"), Map.entry("wireless", "wireless"), Map.entry("pon", "sfp"));
            var speeds = Set.of("unknown", "10m", "100m", "1g", "10g", "25g", "40g", "50g", "100g", "200g", "400g", "800g");
            if (node.linkInterfaces() != null) {
                if (node.groupId() == null && !node.linkInterfaces().isEmpty()) throw invalid();
                if (node.linkInterfaces().size() > 1000) throw invalid();
                var enabled = new HashSet<List<String>>();
                for (var entry : node.linkInterfaces()) {
                    if (entry == null || entry.hostId() == null || entry.name() == null || entry.name().isBlank()
                        || entry.name().length() > 128 || !connectionHostMatches(node, entry.hostId())
                        || entry.connector() == null || !connectors.containsKey(entry.connector())
                        || entry.capacity() == null || !speeds.contains(entry.capacity())
                        || !enabled.add(List.of(entry.hostId(), entry.name())))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revise as interfaces habilitadas do grupo: host membro, interface única por host, conector e capacidade válidos.");
                }
            }
            var slots = new HashMap<String, Slot>();
            for (var slot : node.slots()) {
                if (slot == null || slot.id() == null || slot.id().isBlank() || slot.id().length() > 80
                    || slots.putIfAbsent(slot.id(), slot) != null || slot.name() == null || slot.name().isBlank()
                    || slot.name().length() > 80 || slot.capacity() == null
                    || (slot.connector() == null ? !capacities.containsKey(slot.capacity())
                        : !connectors.containsKey(slot.connector()) || !speeds.contains(slot.capacity()))
                    || slot.count() < 1 || slot.count() > 96) throw invalid();
            }
            if (!slots.isEmpty() && node.slots().stream().mapToLong(Slot::count).sum() != node.ports().size()) throw invalid();
            for (var slot : node.slots()) {
                if (slot.interfaceNames() != null && (slot.interfaceNames().size() != slot.count()
                    || slot.interfaceNames().stream().anyMatch(n -> n == null || n.isBlank() || n.length() > 128)
                    || new HashSet<>(slot.interfaceNames()).size() != slot.count())) throw invalid();
            }
            if (node.slots().stream().filter(slot -> "wireless".equals(slot.connector())).mapToLong(Slot::count).sum() > 1
                || node.ports().stream().filter(Objects::nonNull).filter(port -> "wireless".equals(port.connector()) || "wireless".equals(port.type())).count() > 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "É permitida apenas uma interface Wireless por equipamento.");
            var slotCounts = new HashMap<String, Integer>();
            var portIds = new HashSet<String>();
            for (var port : node.ports()) {
                if (port == null || port.id() == null || port.id().isBlank() || port.id().length() > 80
                    || !portIds.add(port.id()) || port.type() == null
                    || !Set.of("rj45", "sfp", "qsfp", "wireless").contains(port.type())) throw invalid();
                if (!slots.isEmpty() || port.slotId() != null) {
                    var slot = slots.get(port.slotId());
                    if (slot == null) throw invalid();
                    int index = slotCounts.merge(slot.id(), 1, Integer::sum);
                    if (index > slot.count() || !slot.capacity().equals(port.capacity())
                        || !java.util.Objects.equals(slot.connector(), port.connector())
                        || !(slot.connector() == null ? capacities.get(slot.capacity()) : connectors.get(slot.connector())).equals(port.type())
                        || !(slot.interfaceNames() == null ? slot.name() + index : slot.interfaceNames().get(index - 1)).equals(port.name())) throw invalid();
                }
            }
        }
        var pairs = new HashSet<Set<List<String>>>();
        var occupied = new HashSet<List<String>>();
        var occupiedInterfaces = new HashSet<List<String>>();
        for (var link : layout.links()) {
            if (link == null || !ids.contains(link.from()) || !ids.contains(link.to()) || link.from().equals(link.to())) throw invalid();
            if (!Set.of("straight", "corners").contains(link.style())
                || !Set.of("straight", "curved").contains(link.lineStyle())
                || (link.appearance() != null && !Set.of("solid", "dashed", "solid-pulses", "dashed-pulses").contains(link.appearance()))) throw invalid();
            if ((link.mappedConnectionId() == null) != (link.connection() == null)) throw invalid();
            if (link.mappedConnectionId() != null) {
                var c = link.connection();
                if (c == null || !link.mappedConnectionId().equals(c.id()) || c.name() == null
                    || c.name().isBlank() || c.name().length() > 120
                    || c.interfaceA() == null || c.interfaceA().isBlank() || c.interfaceA().length() > 128
                    || c.interfaceB() == null || c.interfaceB().isBlank() || c.interfaceB().length() > 128
                    || c.hostA() == null || c.hostA().equals(c.hostB())
                    || !connectionHostMatches(nodes.get(link.from()), c.hostA())
                    || !connectionHostMatches(nodes.get(link.to()), c.hostB())) throw invalid();
                for (var endpoint : List.of(Map.entry(nodes.get(link.from()), List.of(c.hostA(), c.interfaceA())),
                        Map.entry(nodes.get(link.to()), List.of(c.hostB(), c.interfaceB())))) {
                    var element = endpoint.getKey();
                    if (element.groupId() != null && element.linkInterfaces() != null
                        && element.linkInterfaces().stream().noneMatch(entry -> entry.hostId().equals(endpoint.getValue().get(0))
                            && entry.name().equals(endpoint.getValue().get(1))))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A interface da conexão não está habilitada no grupo.");
                }
                for (var endpoint : List.of(Map.entry(nodes.get(link.from()), c.interfaceA()), Map.entry(nodes.get(link.to()), c.interfaceB()))) {
                    var element = endpoint.getKey();
                    if (element.ports() != null && !element.ports().isEmpty()
                        && element.ports().stream().noneMatch(port -> endpoint.getValue().equals(port.name())))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A interface da conexão não está cadastrada no elemento do mapa.");
                }
            }
            var usedInterfaces = new HashSet<List<String>>();
            if (link.connection() != null) {
                var c = link.connection();
                if (!mappedInterfaceIsPon(nodes.get(link.from()), c.hostA(), c.interfaceA(), nodes))
                    usedInterfaces.add(List.of(link.from(), c.hostA(), c.interfaceA()));
                if (!mappedInterfaceIsPon(nodes.get(link.to()), c.hostB(), c.interfaceB(), nodes))
                    usedInterfaces.add(List.of(link.to(), c.hostB(), c.interfaceB()));
            }
            for (var point : link.points()) {
                if (point == null || !Double.isFinite(point.x()) || !Double.isFinite(point.y())) throw invalid();
            }
            var endpoints = List.of(List.of(link.from(), link.fromPort() == null ? "" : link.fromPort()),
                List.of(link.to(), link.toPort() == null ? "" : link.toPort()));
            var pair = Set.copyOf(endpoints);
            if (nodes.get(link.from()).groupId() != null && nodes.get(link.to()).groupId() != null
                && link.fromPort() == null && link.toPort() == null && link.connection() != null) {
                var c = link.connection();
                pair = Set.of(List.of(link.from(), "", c.hostA(), c.interfaceA()),
                    List.of(link.to(), "", c.hostB(), c.interfaceB()));
            }
            if (!pairs.add(pair))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Já existe uma conexão entre essas mesmas extremidades.");
            for (var endpoint : endpoints) {
                if (endpoint.get(1).isEmpty()) continue;
                var port = nodes.get(endpoint.get(0)).ports().stream()
                    .filter(candidate -> candidate.id().equals(endpoint.get(1))).findFirst()
                    .orElseThrow(this::invalid);
                if (!"pon".equals(port.connector())) {
                    var element = nodes.get(endpoint.get(0));
                    if (!occupied.add(endpoint))
                        throw interfaceInUse(element.hostId(), element.name(),
                            port.name() == null || port.name().isBlank() ? port.id() : port.name());
                    if (element.hostId() != null && port.name() != null && !port.name().isBlank())
                        usedInterfaces.add(List.of(element.id(), element.hostId(), port.name()));
                }
            }
            for (var iface : usedInterfaces) {
                if (!occupiedInterfaces.add(iface))
                    throw interfaceInUse(iface.get(1), iface.get(1), iface.get(2));
            }
        }
        long now = System.currentTimeMillis();
        var data = json.writeValueAsString(layout);
        if (input.id() == null) {
            String id = UUID.randomUUID().toString();
            repository.save(new NetworkMapEntity(id, 1, data, now));
            return new Saved(id, 1, layout, now);
        }
        if (repository.updateLayout(input.id(), input.revision(), data, now) != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return new Saved(input.id(), input.revision() + 1, layout, now);
    }

    private ResponseStatusException interfaceInUse(String hostId, String fallbackName, String interfaceName) {
        String hostName = inventory.hosts().stream().filter(host -> host.id().equals(hostId))
            .map(Host::name).filter(name -> name != null && !name.isBlank()).findFirst().orElse(fallbackName);
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "A interface %s de %s já está em uso em outra conexão do mapa.".formatted(interfaceName, hostName));
    }

    private void validateHierarchy(Saved input, List<NetworkMapEntity> hierarchy) throws JsonProcessingException {
        var parents = new HashMap<String, String>();
        var layouts = new LinkedHashMap<String, Layout>();
        for (var entity : hierarchy) {
            if (!entity.id().equals(input.id())) layouts.put(entity.id(), json.readValue(entity.layout(), Layout.class));
        }
        layouts.put(input.id() == null ? UUID.randomUUID().toString() : input.id(), input.layout());
        for (var entry : layouts.entrySet()) {
            for (var node : entry.getValue().nodes()) {
                if (node.groupId() == null || node.subMapId() == null) continue;
                if (parents.putIfAbsent(node.subMapId(), entry.getKey()) != null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Um submapa só pode estar vinculado a um elemento de um mapa principal.");
                }
            }
        }
        for (var child : parents.keySet()) {
            var visited = new HashSet<String>();
            for (String id = child; id != null; id = parents.get(id)) {
                if (!visited.add(id)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A hierarquia de submapas não pode formar um ciclo.");
            }
        }
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Topologia inválida");
    }
}
