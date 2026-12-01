package br.com.scriptping.ipam;

import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.hosts.ManagedHost;
import br.com.scriptping.maps.MapZabbixReadings;
import br.com.scriptping.web.BreadcrumbItem;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class IpamController {
    public enum Purpose {
        MANAGEMENT("Gerência"), PPPOE("PPPoE"), CUSTOMER("Cliente dedicado"), TRANSPORT("Transporte"),
        INTERCONNECT("Interconexão"), INTERNAL("Serviço interno"), OTHER("Outros");

        private final String label;
        Purpose(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public enum Status {
        ACTIVE("Em uso"), PLANNED("Planejada"), RETIRED("Desativada");

        private final String label;
        Status(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    private final IpamRepository repository;
    private final HostRepository hosts;
    private final MapZabbixReadings interfaces;

    private final IpamAddresses addresses;

    public IpamController(IpamRepository repository, HostRepository hosts, MapZabbixReadings interfaces, IpamAddresses addresses) {
        this.repository = repository;
        this.hosts = hosts;
        this.interfaces = interfaces;
        this.addresses = addresses;
    }

    @GetMapping("/ipam")
    public String index() {
        return "redirect:/ipam/redes";
    }

    @GetMapping("/ipam/redes")
    @org.springframework.transaction.annotation.Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public String prefixes(Model model) {
        prepare(model, "prefixes");
        var prefixes = repository.prefixes(null);
        var tree = PrefixTree.rows(prefixes, repository.prefixParents(prefixes));
        var overview = addresses.overview(prefixes, tree);
        model.addAttribute("tree", tree);
        model.addAttribute("prefixUsage", overview.usage());
        return "ipam";
    }

    @GetMapping("/ipam/redes/{id}")
    @org.springframework.transaction.annotation.Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public String prefix(@PathVariable long id, @RequestParam(defaultValue = "prefixo") String aba,
                         @RequestParam(defaultValue = "grouped") String modo,
                         @RequestParam(defaultValue = "") String status,
                         @RequestParam(defaultValue = "1") String pagina,
                         @RequestParam(defaultValue = "0") int coluna,
                         @RequestParam(defaultValue = "false") boolean decrescente, Model model) {
        prepare(model, "prefix");
        var prefixes = repository.prefixes(null);
        var tree = PrefixTree.rows(prefixes, repository.prefixParents(prefixes));
        var detail = tree.stream().filter(row -> row.prefix().id() == id).findFirst().orElseThrow(IpamController::notFound);
        int start = tree.indexOf(detail) + 1;
        int end = start;
        while (end < tree.size() && tree.get(end).depth() > detail.depth()) end++;
        model.addAttribute("detail", detail);
        boolean ipTab = "ips".equals(aba);
        model.addAttribute("ipTab", ipTab);
        model.addAttribute("prefixDetailTab", !ipTab);
        if (!ipTab) {
            var overview = addresses.overview(prefixes, tree.subList(start - 1, end));
            model.addAttribute("prefixUsage", overview.usage());
            model.addAttribute("nextAddresses", overview.nextAddresses());
        }
        if (ipTab || Boolean.TRUE.equals(model.asMap().get("isAdmin"))) {
            if (!pagina.matches("[0-9]{1,40}")) throw new IllegalArgumentException("Página inválida.");
            if (ipTab) {
                var addressView = addresses.view(id, prefixes, modo, status, new BigInteger(pagina), coluna, decrescente);
                model.addAttribute("addressView", addressView);
                model.addAttribute("addressHosts", addressView.hosts());
                model.addAttribute("addressStates", IpamAddresses.State.values());
            } else {
                model.addAttribute("addressHosts", addresses.editorHosts());
            }
        }
        var byId = tree.stream().collect(Collectors.toMap(row -> row.prefix().id(), Function.identity()));
        var breadcrumbs = new ArrayDeque<BreadcrumbItem>();
        breadcrumbs.add(new BreadcrumbItem(detail.prefix().cidr()));
        for (Long parent = detail.parent(); parent != null; parent = byId.get(parent).parent()) {
            var ancestor = byId.get(parent).prefix();
            breadcrumbs.addFirst(new BreadcrumbItem(ancestor.cidr(), "/ipam/redes/" + ancestor.id()));
        }
        breadcrumbs.addFirst(new BreadcrumbItem("Prefixos", "/ipam/redes"));
        breadcrumbs.addFirst(new BreadcrumbItem("IPAM", "/ipam"));
        model.addAttribute("breadcrumbs", breadcrumbs);
        model.addAttribute("tree", tree.subList(start, end));
        model.addAttribute("treeBaseDepth", detail.depth() + 1);
        return "ipam";
    }

    @GetMapping("/ipam/vlans")
    public String vlans(Model model) {
        prepare(model, "vlans");
        return "ipam";
    }

    @GetMapping("/ipam/vlans/{id}")
    public String vlan(@PathVariable long id, Model model) {
        var vlans = prepare(model, "memberships");
        var vlan = vlans.stream().filter(row -> row.id() == id).findFirst().orElseThrow(IpamController::notFound);
        var inventory = hosts.all().stream()
            .sorted(Comparator.comparing(ManagedHost::visibleName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ManagedHost::id)).toList();
        model.addAttribute("vlan", vlan);
        model.addAttribute("breadcrumbs", List.of(new BreadcrumbItem("IPAM", "/ipam"),
            new BreadcrumbItem("VLANs", "/ipam/vlans"), new BreadcrumbItem("VLAN " + vlan.vid())));
        model.addAttribute("prefixes", repository.prefixes(id));
        model.addAttribute("memberships", repository.memberships(id));
        model.addAttribute("hosts", inventory);
        model.addAttribute("hostsById", inventory.stream().collect(Collectors.toMap(ManagedHost::id, ManagedHost::visibleName)));
        return "ipam";
    }

    private List<IpamRepository.Vlan> prepare(Model model, String view) {
        var vlans = repository.vlans();
        model.addAttribute("view", view);
        model.addAttribute("ipTab", false);
        model.addAttribute("prefixDetailTab", false);
        model.addAttribute("vlans", vlans);
        model.addAttribute("vlansById", vlans.stream().collect(Collectors.toMap(IpamRepository.Vlan::id, Function.identity())));
        model.addAttribute("purposes", Purpose.values());
        if (view.equals("prefixes") || view.equals("prefix")) {
            var prefixPurposes = new java.util.LinkedHashMap<String, String>();
            for (var purpose : Purpose.values()) prefixPurposes.put(purpose.name(), purpose.getLabel());
            for (var purpose : repository.prefixPurposes()) prefixPurposes.putIfAbsent(purpose, purpose);
            model.addAttribute("prefixPurposes", prefixPurposes);
        }
        model.addAttribute("statuses", Status.values());
        model.addAttribute("purposeLabels", java.util.Arrays.stream(Purpose.values())
            .collect(Collectors.toMap(Purpose::name, Purpose::getLabel)));
        model.addAttribute("statusLabels", java.util.Arrays.stream(Status.values())
            .collect(Collectors.toMap(Status::name, Status::getLabel)));
        return vlans;
    }

    @PostMapping("/api/ipam/prefixes/{id}/addresses")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveAddress(@PathVariable long id, @RequestBody IpamAddresses.Input input) {
        addresses.save(id, input);
    }

    @DeleteMapping("/api/ipam/prefixes/{id}/addresses/{addressId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAddress(@PathVariable long id, @PathVariable long addressId) {
        addresses.delete(id, addressId);
    }

    @GetMapping("/api/ipam/interfaces/{hostId}")
    @ResponseBody
    public List<String> interfaceNames(@PathVariable String hostId) {
        hosts.require(hostId);
        return interfaces.discover(hostId, true).stream().map(row -> row.get("name")).toList();
    }

    @PostMapping("/api/ipam/vlans")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveVlan(@RequestBody IpamRepository.Vlan input) {
        if (input.vid() < 1 || input.vid() > 4094) throw new IllegalArgumentException("Informe um VLAN ID entre 1 e 4094.");
        var domain = input.domain() == null || input.domain().isBlank() ? "padrão" : input.domain();
        try {
            requireChanged(repository.save(new IpamRepository.Vlan(input.id(), input.vid(),
                required(domain, 120, "Domínio L2").toLowerCase(Locale.ROOT),
                required(input.name(), 120, "Nome"), purpose(input.purpose()), status(input.status()),
                bounded(input.description(), 1000, "Descrição"))));
        } catch (DuplicateKeyException ex) {
            throw conflict("Esse VLAN ID já está cadastrado neste domínio L2.");
        }
    }

    record SuperiorPrefix(long id, String cidr) {}

    @GetMapping("/api/ipam/prefixes/parent")
    @ResponseBody
    public org.springframework.http.ResponseEntity<SuperiorPrefix> prefixParent(
        @RequestParam String cidr, @RequestParam(defaultValue = "0") long id
    ) {
        var child = IpPrefix.parse(required(cidr, 49, "Prefixo"));
        IpamRepository.Prefix closest = null;
        int longest = -1;
        for (var candidate : repository.prefixes(null)) {
            if (candidate.id() == id) continue;
            var parent = IpPrefix.parse(candidate.cidr());
            if (parent.bits() != child.bits() || parent.length() >= child.length() || parent.length() <= longest) continue;
            if (child.network().shiftRight(parent.bits() - parent.length())
                .equals(parent.network().shiftRight(parent.bits() - parent.length()))) {
                closest = candidate;
                longest = parent.length();
            }
        }
        return closest == null ? org.springframework.http.ResponseEntity.noContent().build()
            : org.springframework.http.ResponseEntity.ok(new SuperiorPrefix(closest.id(), closest.cidr()));
    }

    record PrefixInput(long id, String cidr, String purpose, String status, String gateway, Long vlanId,
                       String description, Boolean allUsable, Boolean fullyUtilized) {}

    @PostMapping("/api/ipam/prefixes")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void savePrefix(@RequestBody PrefixInput input, @RequestParam(required = false) Long parentId) {
        var cidr = IpPrefix.parse(required(input.cidr(), 49, "Prefixo"));
        if (parentId != null) {
            var parent = repository.prefixes(null).stream().filter(row -> row.id() == parentId)
                .findFirst().orElseThrow(IpamController::notFound);
            var network = IpPrefix.parse(parent.cidr());
            if (input.id() != 0 || cidr.length() <= network.length() || !network.contains(cidr)) {
                throw new IllegalArgumentException("Informe um subprefixo dentro de " + parent.cidr() + ".");
            }
        }
        var gateway = bounded(input.gateway(), 45, "Gateway");
        try {
            requireChanged(repository.save(new IpamRepository.Prefix(input.id(), cidr.canonical(),
                bounded(input.purpose(), 32, "Finalidade"), status(input.status()),
                gateway.isEmpty() ? null : cidr.gateway(gateway), input.vlanId(),
                bounded(input.description(), 1000, "Descrição"), Boolean.TRUE.equals(input.allUsable()),
                Boolean.TRUE.equals(input.fullyUtilized())), input.gateway() == null, input.allUsable(), input.fullyUtilized()));
        } catch (DuplicateKeyException ex) {
            throw conflict("Este prefixo já está cadastrado.");
        } catch (DataIntegrityViolationException ex) {
            throw conflict("A VLAN selecionada não está mais disponível.");
        }
    }

    @PostMapping("/api/ipam/vlans/{vlanId}/interfaces")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveMembership(@PathVariable long vlanId, @RequestBody IpamRepository.Membership input) {
        String hostId = required(input.hostId(), 255, "Equipamento");
        hosts.require(hostId);
        if (!"TAGGED".equals(input.mode()) && !"UNTAGGED".equals(input.mode())) {
            throw new IllegalArgumentException("Selecione Tagged ou Untagged.");
        }
        try {
            requireChanged(repository.save(vlanId, new IpamRepository.Membership(input.id(), hostId,
                required(input.interfaceName(), 255, "Interface"), input.mode(), bounded(input.description(), 1000, "Descrição"))));
        } catch (DuplicateKeyException ex) {
            throw conflict("Esta interface já está associada à VLAN.");
        } catch (DataIntegrityViolationException ex) {
            throw conflict("O equipamento ou a VLAN não está mais disponível.");
        }
    }

    @DeleteMapping("/api/ipam/vlans/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteVlan(@PathVariable long id) {
        try {
            requireChanged(repository.deleteVlan(id));
        } catch (DataIntegrityViolationException ex) {
            throw conflict("Remova os vínculos com redes IP e interfaces antes de excluir a VLAN.");
        }
    }

    @DeleteMapping("/api/ipam/prefixes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePrefix(@PathVariable long id) {
        addresses.deletePrefix(id);
    }

    @PostMapping("/api/ipam/prefixes/bulk-delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @org.springframework.transaction.annotation.Transactional
    public void deletePrefixes(@RequestBody List<Long> ids) {
        validateSelection(ids, 50);
        var prefixLengths = repository.prefixes(null).stream().collect(Collectors.toMap(
            IpamRepository.Prefix::id, prefix -> IpPrefix.parse(prefix.cidr()).length()));
        ids.stream().distinct().sorted(Comparator.<Long>comparingInt(id -> prefixLengths.getOrDefault(id, -1))
            .reversed().thenComparingLong(Long::longValue)).forEach(this::deletePrefix);
    }

    @PostMapping("/api/ipam/vlans/bulk-delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @org.springframework.transaction.annotation.Transactional
    public void deleteVlans(@RequestBody List<Long> ids) {
        validateSelection(ids, 25);
        ids.stream().distinct().sorted().forEach(this::deleteVlan);
    }

    private static void validateSelection(List<Long> ids, int limit) {
        if (ids.isEmpty() || ids.size() > limit || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("Selecione de 1 a " + limit + " registros válidos.");
        }
    }

    @DeleteMapping("/api/ipam/vlans/{vlanId}/interfaces/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMembership(@PathVariable long vlanId, @PathVariable long id) {
        requireChanged(repository.deleteMembership(vlanId, id));
    }

    private static String required(String value, int max, String field) {
        String cleaned = bounded(value, max, field);
        if (cleaned.isEmpty()) throw new IllegalArgumentException("Preencha o campo " + field + ".");
        return cleaned;
    }

    private static String bounded(String value, int max, String field) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.length() > max) throw new IllegalArgumentException("Campo " + field + " excede " + max + " caracteres.");
        return cleaned;
    }

    private static String purpose(String value) {
        try { return Purpose.valueOf(required(value, 32, "Finalidade")).name(); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Selecione uma finalidade válida."); }
    }

    private static String status(String value) {
        try { return Status.valueOf(required(value, 32, "Status")).name(); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Selecione um status válido."); }
    }

    private static void requireChanged(boolean changed) {
        if (!changed) throw notFound();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro do IPAM não encontrado.");
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> invalid(IllegalArgumentException ex) {
        return Map.of("message", ex.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    @ResponseBody
    org.springframework.http.ResponseEntity<Map<String, String>> requestError(ResponseStatusException ex) {
        return org.springframework.http.ResponseEntity.status(ex.getStatusCode()).body(Map.of("message", ex.getReason()));
    }
}
