package br.com.scriptping.ipam;

import java.math.BigInteger;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class PrefixTree {
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    record Row(IpamRepository.Prefix prefix, Long parent, int depth, boolean branch, int children, String usable,
               BigInteger usableCount, IpamUtilization allocation) {
        public String status() {
            return branch && "ACTIVE".equals(prefix.status()) ? "CONTAINER" : prefix.status();
        }
    }
    private record Node(IpamRepository.Prefix prefix, IpPrefix network) {
        BigInteger size() {
            return BigInteger.ONE.shiftLeft(network.bits() - network.length());
        }

        BigInteger usable() {
            return !prefix.allUsable() && network.bits() == 32 && network.length() <= 30 ? size().subtract(BigInteger.TWO) : size();
        }
    }

    private PrefixTree() {}

    static List<IpamRepository.Parent> localParents(List<IpamRepository.Prefix> prefixes) {
        var nodes = nodes(prefixes);
        var ids = new HashMap<IpPrefix, Long>();
        for (var node : nodes) ids.put(node.network(), node.prefix().id());
        var result = new ArrayList<IpamRepository.Parent>();
        for (var node : nodes) {
            var network = node.network();
            for (int length = network.length() - 1; length >= 0; length--) {
                int shift = network.bits() - length;
                var parent = new IpPrefix(network.bits(), network.network().shiftRight(shift).shiftLeft(shift), length);
                Long id = ids.get(parent);
                if (id != null) {
                    result.add(new IpamRepository.Parent(node.prefix().id(), id));
                    break;
                }
            }
        }
        return result;
    }

    static List<Row> rows(List<IpamRepository.Prefix> prefixes, List<IpamRepository.Parent> parents) {
        var nodes = nodes(prefixes);
        var ids = new java.util.HashSet<Long>();
        for (var node : nodes) ids.add(node.prefix().id());
        var parentById = new HashMap<Long, Long>();
        for (var parent : parents) {
            if (ids.contains(parent.parentId())) parentById.put(parent.childId(), parent.parentId());
        }
        var children = new HashMap<Long, List<Node>>();
        for (var node : nodes) children.computeIfAbsent(parentById.get(node.prefix().id()), key -> new ArrayList<>()).add(node);
        var result = new ArrayList<Row>();
        append(result, children, null, 0);
        return result;
    }

    private static List<Node> nodes(List<IpamRepository.Prefix> prefixes) {
        return prefixes.stream().map(prefix -> new Node(prefix, IpPrefix.parse(prefix.cidr())))
            .sorted(Comparator.comparingInt((Node node) -> node.network().bits())
                .thenComparing(node -> node.network().network())
                .thenComparingInt(node -> node.network().length())).toList();
    }

    private static void append(List<Row> result, Map<Long, List<Node>> children, Long parent, int depth) {
        for (var node : children.getOrDefault(parent, List.of())) {
            long id = node.prefix().id();
            var nested = children.getOrDefault(id, List.of());
            var allocated = node.prefix().fullyUtilized() ? node.size() : nested.stream().map(Node::size).reduce(BigInteger.ZERO, BigInteger::add);
            var allocation = new IpamUtilization(allocated, node.size(),
                node.prefix().fullyUtilized() ? "Ocupação integral configurada" : "Alocação em subprefixos");
            result.add(new Row(node.prefix(), parent, depth, !nested.isEmpty(), nested.size(),
                NumberFormat.getIntegerInstance(PT_BR).format(node.usable()), node.usable(), allocation));
            append(result, children, id, depth + 1);
        }
    }
}
