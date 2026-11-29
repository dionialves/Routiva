package br.com.scriptping.ipam;

import static java.math.BigInteger.ONE;
import static java.math.BigInteger.ZERO;

import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.hosts.ManagedHost;
import java.math.BigInteger;
import java.text.Collator;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class IpamAddresses {
    static final int PAGE_SIZE = 50;
    private static final BigInteger PAGE = BigInteger.valueOf(PAGE_SIZE);
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");

    enum State {
        USED("Em uso"), RESERVED("Reservado"), FREE("Disponível"), CONFLICT("Conflito");

        private final String label;
        State(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    record Block(IpamRepository.Prefix prefix, IpPrefix network) {}
    record Range(BigInteger first, BigInteger last, Block owner, boolean full) {
        BigInteger size() { return last.subtract(first).add(ONE); }
        boolean contains(BigInteger value) { return value.compareTo(first) >= 0 && value.compareTo(last) <= 0; }
    }
    record Observed(String hostId, String hostName, String interfaceName, String accessAddress) {}
    record Row(String address, String first, String last, String count, boolean grouped, State state,
               List<Observed> hosts, long id, String hostId, String interfaceName, String description,
               String origin, boolean locked, boolean editable, String editState) {}
    record View(List<Row> rows, String nextAddress, String page, String total,
                String filter, String mode, int sortColumn, boolean descending, List<ManagedHost> hosts) {}
    record Input(long id, String original, String address, String state, String hostId,
                 String interfaceName, String description, String first, String last, boolean locked) {}

    private record Span(Range range, BigInteger first, BigInteger last, State state,
                        IpamAddressRepository.Entry manual, List<Observed> observed) {
        BigInteger size() { return last.subtract(first).add(ONE); }
    }
    private record Snapshot(Block root, List<Range> ranges, List<ManagedHost> hosts,
                            Map<String, ManagedHost> byHost, TreeMap<BigInteger, IpamAddressRepository.Entry> manual,
                            TreeMap<BigInteger, List<Observed>> observed) {}

    private final IpamRepository prefixes;
    private final IpamAddressRepository addresses;
    private final HostRepository inventory;

    IpamAddresses(IpamRepository prefixes, IpamAddressRepository addresses, HostRepository inventory) {
        this.prefixes = prefixes;
        this.addresses = addresses;
        this.inventory = inventory;
    }

    View view(long id, List<IpamRepository.Prefix> configured, String mode, String filter, BigInteger requestedPage,
              int sortColumn, boolean descending) {
        Snapshot snapshot = snapshot(id, configured);
        List<Span> spans = spans(snapshot);
        boolean individual = "individual".equals(mode);
        int column = individual && sortColumn >= 1 && sortColumn <= 4 ? sortColumn : 0;
        State selected = filter == null || filter.isBlank() ? null : state(filter);
        var matching = new ArrayList<Span>();
        for (var span : spans) {
            if (selected == null || span.state() == selected) matching.add(span);
        }
        if (column == 0 && descending) {
            Collections.reverse(matching);
        } else if (column != 0) {
            var collator = Collator.getInstance(PT_BR);
            collator.setStrength(Collator.PRIMARY);
            var labels = descending ? collator.reversed() : collator;
            var keys = matching.stream().collect(Collectors.toMap(Span::first,
                span -> sortLabel(snapshot, span, column)));
            matching.sort(Comparator.comparing(span -> {
                String key = keys.get(span.first());
                return key.isBlank() ? null : key;
            }, Comparator.nullsLast(labels)));
        }
        BigInteger total = matching.stream().map(span -> rowCount(span, individual)).reduce(ZERO, BigInteger::add);
        BigInteger page = requestedPage.max(ONE).min(total.add(PAGE).subtract(ONE).divide(PAGE).max(ONE));
        BigInteger skip = page.subtract(ONE).multiply(PAGE);
        var rows = new ArrayList<Row>(PAGE_SIZE);
        for (var span : matching) {
            BigInteger size = rowCount(span, individual);
            if (skip.compareTo(size) >= 0) {
                skip = skip.subtract(size);
                continue;
            }
            if (!individual && span.state() == State.FREE) {
                rows.add(row(snapshot, span, span.first(), span.last(), true));
            } else {
                boolean reverseAddresses = column == 0 && descending;
                for (var offset = skip; offset.compareTo(size) < 0 && rows.size() < PAGE_SIZE; offset = offset.add(ONE)) {
                    var value = reverseAddresses ? span.last().subtract(offset) : span.first().add(offset);
                    rows.add(row(snapshot, span, value, value, false));
                }
            }
            if (rows.size() == PAGE_SIZE) break;
            skip = ZERO;
        }
        String next = spans.stream().filter(span -> span.state() == State.FREE).findFirst()
            .map(span -> cidr(span.range(), span.first())).orElse(null);
        return new View(rows, next, page.toString(), total.toString(),
            selected == null ? "" : selected.name(), individual ? "individual" : "grouped", column, descending, snapshot.hosts());
    }

    private static BigInteger rowCount(Span span, boolean individual) {
        return !individual && span.state() == State.FREE ? ONE : span.size();
    }

    private static String sortLabel(Snapshot snapshot, Span span, int column) {
        if (column == 1) return span.state().getLabel();
        var row = row(snapshot, span, span.first(), span.first(), false);
        return switch (column) {
            case 2 -> row.hosts().stream().map(Observed::hostName).collect(Collectors.joining(" "));
            case 3 -> row.hosts().stream().map(Observed::interfaceName).collect(Collectors.joining(" "));
            case 4 -> row.description();
            default -> throw new IllegalArgumentException("Coluna de ordenação inválida.");
        };
    }

    record PrefixUsage(BigInteger total, BigInteger used, BigInteger reserved) {
        static final PrefixUsage EMPTY = new PrefixUsage(ZERO, ZERO, ZERO);

        PrefixUsage add(PrefixUsage other) {
            return new PrefixUsage(total.add(other.total), used.add(other.used), reserved.add(other.reserved));
        }

        public String usefulLabel() { return format(total); }
        public IpamUtilization utilization() {
            return new IpamUtilization(used.add(reserved), total, "Endereços IP utilizados ou reservados");
        }
    }

    record PrefixOverview(Map<Long, PrefixUsage> usage, Map<Long, String> nextAddresses) {}

    PrefixOverview overview(List<IpamRepository.Prefix> configured, List<PrefixTree.Row> tree) {
        var usage = new java.util.HashMap<Long, PrefixUsage>();
        var byId = tree.stream().collect(Collectors.toMap(row -> row.prefix().id(), Function.identity()));
        var nextAddresses = new java.util.HashMap<Long, String>();
        var hosts = inventory.all();
        var interfaces = inventory.inventoryInterfaces();
        for (var row : tree) {
            if (row.parent() != null && byId.containsKey(row.parent())) continue;
            for (var span : spans(snapshot(row.prefix().id(), configured, hosts, interfaces))) {
                var size = span.size();
                var used = span.state() == State.USED || span.state() == State.CONFLICT ? size : ZERO;
                var reserved = span.state() == State.RESERVED ? size : ZERO;
                usage.merge(span.range().owner().prefix().id(), new PrefixUsage(size, used, reserved), PrefixUsage::add);
                if (span.state() == State.FREE && !nextAddresses.containsKey(row.prefix().id())) {
                    nextAddresses.put(row.prefix().id(), cidr(span.range(), span.first()));
                }
            }
        }
        for (var row : tree.reversed()) {
            var current = usage.computeIfAbsent(row.prefix().id(), id -> PrefixUsage.EMPTY);
            if (row.parent() != null && byId.containsKey(row.parent())) {
                usage.merge(row.parent(), current, PrefixUsage::add);
            }
        }
        return new PrefixOverview(usage, nextAddresses);
    }

    @Transactional
    public void save(long prefixId, Input input) {
        Snapshot snapshot = lockedSnapshot(prefixId);
        IpPrefix address = parseInput(snapshot.root(), input.address());
        var value = address.network();
        Range range = requireRange(snapshot, value);
        validateSelection(snapshot, input, value);

        var previous = input.id() == 0 ? null : snapshot.manual().values().stream()
            .filter(entry -> entry.id() == input.id()).findFirst().orElseThrow(IpamAddresses::notFound);
        IpPrefix original = input.original() == null || input.original().isBlank()
            ? null : parseInput(snapshot.root(), input.original());
        if (previous != null && (original == null || !IpPrefix.addressOf(previous.address()).equals(original))) {
            throw conflict("O endereço foi alterado. Atualize a página antes de salvar.");
        }

        var atAddress = snapshot.manual().get(value);
        if (atAddress != null && atAddress.id() != input.id()) throw conflict("Este endereço já está documentado.");
        var observed = snapshot.observed().getOrDefault(value, List.of());
        var originalObserved = original == null ? List.<Observed>of()
            : snapshot.observed().getOrDefault(original.network(), List.of());
        if (input.locked() && originalObserved.isEmpty()) {
            throw conflict("A associação do Zabbix foi alterada. Atualize a página antes de salvar.");
        }
        boolean editingInventory = !originalObserved.isEmpty()
            && (previous == null || !isConflict(previous, originalObserved));
        if (editingInventory && !original.network().equals(value)) {
            throw conflict("O endereço do inventário é controlado pelo Zabbix.");
        }

        State status = state(input.state());
        if (status != State.USED && status != State.RESERVED) throw invalid("Selecione Em uso ou Reservado.");
        String hostId = clean(input.hostId(), 255, "Host");
        String interfaceName = clean(input.interfaceName(), 255, "Interface");
        if (!observed.isEmpty()) {
            boolean editingExisting = original != null && original.network().equals(value);
            if (!editingExisting || observed.size() != 1 || status != State.USED
                || !observed.getFirst().hostId().equals(hostId)) {
                throw conflict("O endereço possui uma associação no inventário do Zabbix.");
            }
            if (previous != null && hostId.equals(previous.hostId()) && isDocumentedInterface(previous.interfaceName())) {
                interfaceName = previous.interfaceName();
            } else if (!observed.getFirst().interfaceName().isBlank()) {
                interfaceName = observed.getFirst().interfaceName();
            }
        } else if (range.full() && atAddress == null) {
            throw conflict("O endereço está em um prefixo marcado como totalmente utilizado.");
        }
        if (hostId.isEmpty() && !interfaceName.isEmpty()) throw invalid("Selecione o host da interface.");
        if (!hostId.isEmpty()) inventory.require(hostId);

        try {
            if (!addresses.save(new IpamAddressRepository.Entry(input.id(), address.addressText(value), status.name(),
                hostId.isEmpty() ? null : hostId, interfaceName, clean(input.description(), 1000, "Descrição")), previous == null ? null : previous.address())) {
                throw notFound();
            }
        } catch (DataIntegrityViolationException ex) {
            throw conflict("O endereço ou o host foi alterado durante o salvamento. Atualize a página.");
        }
    }

    @Transactional
    public void delete(long prefixId, long id) {
        Snapshot snapshot = lockedSnapshot(prefixId);
        var entry = snapshot.manual().values().stream().filter(candidate -> candidate.id() == id)
            .findFirst().orElseThrow(IpamAddresses::notFound);
        if (!addresses.delete(entry)) throw notFound();
    }

    @Transactional
    public void deletePrefix(long id) {
        if (!addresses.lockPrefix(id)) throw notFound();
        var configured = prefixes.prefixes(null);
        var prefix = configured.stream().filter(item -> item.id() == id).findFirst()
            .orElseThrow(IpamAddresses::notFound);
        var network = IpPrefix.parse(prefix.cidr());
        if (prefix.vlanId() != null) {
            throw conflict("Remova o vínculo com a VLAN antes de excluir o prefixo.");
        }
        if (configured.stream().anyMatch(item -> item.id() != id && network.contains(IpPrefix.parse(item.cidr())))) {
            throw conflict("O prefixo possui subprefixos cadastrados.");
        }
        if (addresses.entries(network).stream().anyMatch(item -> network.contains(IpPrefix.addressOf(item.address())))) {
            throw conflict("O prefixo possui endereços IP cadastrados.");
        }
        if (!prefixes.deletePrefix(id)) throw notFound();
    }

    private Snapshot lockedSnapshot(long id) {
        if (!addresses.lockPrefix(id)) throw notFound();
        return snapshot(id, prefixes.prefixes(null));
    }

    List<ManagedHost> editorHosts() {
        return inventory.all().stream().sorted(Comparator.comparing(ManagedHost::visibleName,
            String.CASE_INSENSITIVE_ORDER)).toList();
    }

    private Snapshot snapshot(long id, List<IpamRepository.Prefix> configured) {
        return snapshot(id, configured, editorHosts(), inventory.inventoryInterfaces());
    }

    private Snapshot snapshot(long id, List<IpamRepository.Prefix> configured, List<ManagedHost> hosts,
                              List<HostRepository.InventoryInterface> interfaces) {
        var prefix = configured.stream().filter(candidate -> candidate.id() == id).findFirst()
            .orElseThrow(IpamAddresses::notFound);
        var root = new Block(prefix, IpPrefix.parse(prefix.cidr()));
        var descendants = configured.stream().map(item -> new Block(item, IpPrefix.parse(item.cidr())))
            .filter(item -> item.prefix().id() != id && root.network().contains(item.network()))
            .sorted(Comparator.comparing((Block item) -> item.network().network())
                .thenComparingInt(item -> item.network().length())).toList();
        var ranges = new ArrayList<Range>();
        boolean full = configured.stream().filter(IpamRepository.Prefix::fullyUtilized)
            .anyMatch(item -> IpPrefix.parse(item.cidr()).contains(root.network()));
        partition(root, descendants, 0, descendants.size(), full, ranges);

        var byHost = hosts.stream().collect(Collectors.toMap(ManagedHost::id, Function.identity()));
        var discovered = new TreeMap<BigInteger, Map<String, Observed>>();
        for (var port : interfaces) {
            observe(ranges, root.network(), discovered, byHost.get(port.hostId()), port.ip(),
                port.interfaceId().isBlank() ? "" : "Zabbix #" + port.interfaceId());
        }
        for (var host : hosts) {
            observe(ranges, root.network(), discovered, host, host.useIp() ? host.ip() : host.dns(), "");
        }
        var observed = new TreeMap<BigInteger, List<Observed>>();
        discovered.forEach((value, candidates) -> observed.put(value, List.copyOf(candidates.values())));

        var manual = new TreeMap<BigInteger, IpamAddressRepository.Entry>();
        for (var item : addresses.entries(root.network())) {
            var address = IpPrefix.addressOf(item.address());
            if (address.bits() == root.network().bits() && findRange(ranges, address.network()) != null) {
                manual.put(address.network(), item);
            }
        }
        return new Snapshot(root, ranges, hosts, byHost, manual, observed);
    }

    private static void partition(Block block, List<Block> children, int start, int end, boolean full, List<Range> result) {
        var network = block.network();
        boolean exclude = network.bits() == 32 && network.length() <= 30 && !block.prefix().allUsable();
        BigInteger floor = exclude ? network.network().add(ONE) : network.network();
        BigInteger ceiling = exclude ? network.last().subtract(ONE) : network.last();
        BigInteger cursor = floor;
        for (int index = start; index < end;) {
            Block child = children.get(index);
            int next = index + 1;
            while (next < end && child.network().contains(children.get(next).network())) next++;
            addRange(result, block, cursor, child.network().network().subtract(ONE).min(ceiling), full);
            partition(child, children, index + 1, next, full || child.prefix().fullyUtilized(), result);
            cursor = child.network().last().add(ONE).max(floor);
            index = next;
        }
        addRange(result, block, cursor, ceiling, full);
    }

    private static void addRange(List<Range> ranges, Block block, BigInteger first, BigInteger last, boolean full) {
        if (first.compareTo(last) <= 0) ranges.add(new Range(first, last, block, full));
    }

    private static Range findRange(List<Range> ranges, BigInteger value) {
        int low = 0;
        int high = ranges.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            Range range = ranges.get(middle);
            if (value.compareTo(range.first()) < 0) high = middle - 1;
            else if (value.compareTo(range.last()) > 0) low = middle + 1;
            else return range;
        }
        return null;
    }

    private static void observe(List<Range> ranges, IpPrefix root,
                                TreeMap<BigInteger, Map<String, Observed>> discovered,
                                ManagedHost host, String raw, String port) {
        if (host == null || raw == null || raw.isBlank()) return;
        try {
            IpPrefix address = IpPrefix.addressOf(raw.strip());
            if (address.network().signum() != 0 && address.bits() == root.bits() && findRange(ranges, address.network()) != null) {
                discovered.computeIfAbsent(address.network(), ignored -> new LinkedHashMap<>())
                    .putIfAbsent(host.id(), hostAssociation(host, port));
            }
        } catch (IllegalArgumentException ignored) {
            // Inventory entries may contain unresolved Zabbix macros.
        }
    }

    private static List<Span> spans(Snapshot snapshot) {
        var points = new java.util.TreeSet<>(snapshot.observed().keySet());
        points.addAll(snapshot.manual().keySet());
        var result = new ArrayList<Span>();
        for (var range : snapshot.ranges()) {
            BigInteger cursor = range.first();
            for (var value : points.subSet(range.first(), true, range.last(), true)) {
                addGap(result, range, cursor, value.subtract(ONE));
                var manual = snapshot.manual().get(value);
                var observed = snapshot.observed().getOrDefault(value, List.of());
                State state = isConflict(manual, observed) ? State.CONFLICT : !observed.isEmpty()
                    ? State.USED : State.valueOf(manual.status());
                result.add(new Span(range, value, value, state, manual, observed));
                cursor = value.add(ONE);
            }
            addGap(result, range, cursor, range.last());
        }
        return result;
    }

    private static boolean isConflict(IpamAddressRepository.Entry manual, List<Observed> observed) {
        return observed.size() > 1 || (observed.size() == 1 && manual != null
            && ("RESERVED".equals(manual.status()) || (manual.hostId() != null
                && !observed.getFirst().hostId().equals(manual.hostId()))));
    }

    private static void addGap(List<Span> result, Range range, BigInteger first, BigInteger last) {
        if (first.compareTo(last) <= 0) {
            result.add(new Span(range, first, last, range.full() ? State.USED : State.FREE, null, List.of()));
        }
    }

    private static Row row(Snapshot snapshot, Span span, BigInteger first, BigInteger last, boolean grouped) {
        var manual = span.manual();
        var observed = span.observed();
        boolean locked = !observed.isEmpty() && (manual == null || span.state() != State.CONFLICT);
        var primary = observed.size() == 1 ? observed.getFirst() : null;
        String hostId = locked && primary != null ? primary.hostId() : manual == null ? "" : manual.hostId();
        String port = locked && primary != null
            ? observedInterface(primary, manual) : manual == null || manual.hostId() == null ? "" : manual.interfaceName();
        String origin = observed.isEmpty() ? (manual == null ? "" : "Manual")
            : manual == null ? "Zabbix" : "Zabbix e registro manual";
        var displayHosts = new ArrayList<Observed>();
        for (var host : observed) {
            displayHosts.add(new Observed(host.hostId(), host.hostName(), observedInterface(host, manual), host.accessAddress()));
        }
        if (manual != null && manual.hostId() != null && observed.stream().noneMatch(host -> host.hostId().equals(manual.hostId()))) {
            var host = snapshot.byHost().get(manual.hostId());
            if (host != null) displayHosts.add(hostAssociation(host, manual.interfaceName()));
        }
        String address = cidr(span.range(), first);
        return new Row(address, span.range().owner().network().addressText(first),
            span.range().owner().network().addressText(last), format(last.subtract(first).add(ONE)), grouped,
            span.state(), displayHosts, manual == null ? 0 : manual.id(), hostId, port,
            manual == null ? "" : manual.description(), origin, locked,
            span.state() == State.FREE || manual != null || observed.size() == 1,
            manual == null ? span.state().name() : manual.status());
    }

    private static Observed hostAssociation(ManagedHost host, String interfaceName) {
        String address = host.ip() == null || host.ip().isBlank() ? host.dns() : host.ip();
        return new Observed(host.id(), host.visibleName(), interfaceName, address);
    }

    private static String observedInterface(Observed host, IpamAddressRepository.Entry manual) {
        if (manual != null && host.hostId().equals(manual.hostId()) && isDocumentedInterface(manual.interfaceName())) {
            return manual.interfaceName();
        }
        return host.interfaceName();
    }

    private static boolean isDocumentedInterface(String value) {
        return !value.isBlank() && !value.startsWith("Zabbix #");
    }

    private static String format(BigInteger value) {
        return NumberFormat.getIntegerInstance(PT_BR).format(value);
    }

    private static String cidr(Range range, BigInteger value) {
        var network = range.owner().network();
        return network.addressText(value) + "/" + network.length();
    }

    private static IpPrefix parseInput(Block block, String input) {
        String raw = clean(input, 49, "Endereço IP");
        String[] parts = raw.split("/", -1);
        IpPrefix address = IpPrefix.addressOf(parts[0]);
        if (!block.network().contains(address)) throw invalid("O endereço precisa pertencer ao prefixo atual.");
        if (parts.length > 2 || (parts.length == 2 && (!parts[1].matches("[0-9]{1,3}")
            || Integer.parseInt(parts[1]) > address.bits()))) throw invalid("Máscara de endereço inválida.");
        return address;
    }

    private static Range requireRange(Snapshot snapshot, BigInteger value) {
        Range range = findRange(snapshot.ranges(), value);
        if (range == null) throw invalid("Endereço de rede ou broadcast indisponível para atribuição.");
        return range;
    }

    private static void validateSelection(Snapshot snapshot, Input input, BigInteger value) {
        if (input.first() == null || input.first().isBlank()) return;
        var first = parseInput(snapshot.root(), input.first()).network();
        var last = parseInput(snapshot.root(), input.last()).network();
        if (!requireRange(snapshot, first).contains(last) || value.compareTo(first) < 0 || value.compareTo(last) > 0) {
            throw invalid("Escolha um endereço disponível dentro do intervalo selecionado.");
        }
    }

    private static String clean(String text, int max, String label) {
        String value = text == null ? "" : text.strip();
        if (value.length() > max) throw invalid(label + " excede " + max + " caracteres.");
        return value;
    }

    private static State state(String value) {
        if (value != null) {
            for (var state : State.values()) if (state.name().equals(value)) return state;
        }
        throw invalid("Selecione um status válido.");
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro do IPAM não encontrado.");
    }
}
