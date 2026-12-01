package br.com.scriptping.ipam;

import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class IpamAddressRepository {
    record Entry(long id, String address, String status, String hostId, String interfaceName, String description) {}

    private final JdbcTemplate jdbc;
    private final boolean postgres;

    IpamAddressRepository(JdbcTemplate jdbc, IpamRepository prefixes) {
        this.jdbc = jdbc;
        this.postgres = prefixes.postgres();
    }

    List<Entry> entries(IpPrefix network) {
        String addressColumn = postgres ? "host(address)" : "address";
        String query = "SELECT id, " + addressColumn + ", status, host_id, interface_name, description FROM ipam_address";
        if (postgres && network != null) query += " WHERE address <<= CAST(? AS inet)";
        return jdbc.query(query, (rs, row) -> new Entry(rs.getLong(1), rs.getString(2), rs.getString(3),
            rs.getString(4), rs.getString(5), rs.getString(6)),
            postgres && network != null ? new Object[]{network.canonical()} : new Object[0]);
    }

    record Discovered(String hostId, String interfaceName, String address, int prefixLength, Integer vlanVid, Long lastReadAt, Long manualId) {
        public String cidr() { return address + "/" + prefixLength; }
    }

    List<Discovered> discovered() {
        return jdbc.query("""
            SELECT host_id, interface_name, address, prefix_length, vlan_vid, last_read_at, CAST(NULL AS BIGINT) AS manual_id
            FROM ipam_discovered_address automatic
            WHERE NOT EXISTS (
                SELECT 1 FROM ipam_manual_interface_address manual
                WHERE manual.host_id = automatic.host_id AND manual.interface_name = automatic.interface_name
                    AND manual.address = automatic.address
            )
            UNION ALL
            SELECT host_id, interface_name, address, prefix_length, vlan_vid, updated_at, id
            FROM ipam_manual_interface_address
            ORDER BY host_id, interface_name, address, prefix_length
            """, (rs, row) -> new Discovered(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                rs.getObject(5, Integer.class), rs.getObject(6, Long.class), rs.getObject(7, Long.class)));
    }

    boolean saveManual(Discovered entry) {
        Object[] fields = {entry.hostId(), entry.interfaceName(), entry.address(), entry.prefixLength(),
            entry.vlanVid(), entry.lastReadAt()};
        if (entry.manualId() == null) {
            return jdbc.update("""
                INSERT INTO ipam_manual_interface_address (host_id, interface_name, address, prefix_length, vlan_vid, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, fields) == 1;
        }
        return jdbc.update("""
            UPDATE ipam_manual_interface_address
            SET host_id=?, interface_name=?, address=?, prefix_length=?, vlan_vid=?, updated_at=? WHERE id=?
            """, entry.hostId(), entry.interfaceName(), entry.address(), entry.prefixLength(), entry.vlanVid(),
            entry.lastReadAt(), entry.manualId()) == 1;
    }

    private static final String INVENTORY_SCOPE = """
        AND (last_read_at IS NULL OR last_read_at <= ?) AND (? OR address NOT LIKE '%:%')
        """;

    private List<String> removableInterfaces(String hostId, IpamInterfaceDiscovery.Result result,
                                     IpamDiscoveryRules.Configuration configuration) {
        var names = new LinkedHashSet<String>();
        if (!configuration.rules().isEmpty()) {
            jdbc.queryForList("SELECT DISTINCT interface_name FROM ipam_discovered_address WHERE host_id=?",
                String.class, hostId).stream().filter(name -> configuration.excludes(IpamDiscoveryRules.Field.INTERFACE, name)).forEach(names::add);
        }
        if (result.inventoryReadAt() != null) {
            jdbc.queryForList("SELECT DISTINCT interface_name FROM ipam_discovered_address WHERE host_id=? "
                + INVENTORY_SCOPE, String.class, hostId, result.inventoryReadAt(), result.ipv6Read())
                .stream().filter(name -> !result.observedInterfaces().contains(name)).forEach(names::add);
        }
        return List.copyOf(names);
    }

    private List<Discovered> excludedAddresses(String hostId, IpamDiscoveryRules.Configuration configuration) {
        if (configuration.rules().stream().noneMatch(rule -> rule.field() == IpamDiscoveryRules.Field.IP_ADDRESS)) {
            return List.of();
        }
        return jdbc.query("""
            SELECT interface_name, address, prefix_length
            FROM ipam_discovered_address WHERE host_id=?
            """, (rs, index) -> new Discovered(hostId, rs.getString("interface_name"),
                rs.getString("address"), rs.getInt("prefix_length"), null, null, null), hostId)
            .stream().filter(row -> configuration.excludes(IpamDiscoveryRules.Field.IP_ADDRESS, row.cidr()))
            .toList();
    }

    boolean hasRemovableRecords(String hostId, IpamInterfaceDiscovery.Result result,
                                IpamDiscoveryRules.Configuration configuration) {
        return !removableInterfaces(hostId, result, configuration).isEmpty()
            || !excludedAddresses(hostId, configuration).isEmpty();
    }

    record DiscoveryImport(int inserted, int removed) {}

    DiscoveryImport includeDiscovered(String hostId, List<Discovered> rows, IpamInterfaceDiscovery.Result result,
                                      IpamDiscoveryRules.Configuration configuration) {
        if (jdbc.queryForList("SELECT host_id FROM app_host WHERE host_id=? FOR UPDATE", String.class, hostId).isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "Host não encontrado.");
        }
        int removed = 0;
        String deleteInterface = "DELETE FROM ipam_discovered_address WHERE host_id=? AND interface_name=? ";
        for (String name : removableInterfaces(hostId, result, configuration)) {
            if (configuration.excludes(IpamDiscoveryRules.Field.INTERFACE, name)) {
                removed += jdbc.update(deleteInterface, hostId, name);
            } else {
                removed += jdbc.update(deleteInterface + INVENTORY_SCOPE, hostId, name,
                    result.inventoryReadAt(), result.ipv6Read());
            }
        }
        for (var row : excludedAddresses(hostId, configuration)) {
            if (deleteDiscovered(hostId, row.interfaceName(), row.address(), row.prefixLength())) removed++;
        }
        long readAt = System.currentTimeMillis();
        int inserted = 0;
        for (var row : rows) {
            if (configuration.excludes(row)) continue;
            int refreshed = jdbc.update("""
                UPDATE ipam_discovered_address SET last_read_at=?, vlan_vid=CASE WHEN ? THEN ? ELSE vlan_vid END
                WHERE host_id=? AND interface_name=? AND address=?
                """, readAt, result.vlanRead(), row.vlanVid(), hostId, row.interfaceName(), row.address());
            if (refreshed > 0) continue;
            inserted += jdbc.update("""
                INSERT INTO ipam_discovered_address (host_id, interface_name, address, prefix_length, vlan_vid, last_read_at)
                SELECT ?, ?, ?, ?, ?, ?
                WHERE NOT EXISTS (
                    SELECT 1 FROM ipam_manual_interface_address WHERE host_id=? AND interface_name=? AND address=?
                )
                """, hostId, row.interfaceName(), row.address(), row.prefixLength(), row.vlanVid(), readAt,
                hostId, row.interfaceName(), row.address());
        }
        return new DiscoveryImport(inserted, removed);
    }

    boolean deleteManual(long id) {
        return jdbc.update("DELETE FROM ipam_manual_interface_address WHERE id=?", id) == 1;
    }

    boolean deleteDiscovered(String hostId, String interfaceName, String address, int prefixLength) {
        return jdbc.update("""
            DELETE FROM ipam_discovered_address
            WHERE host_id=? AND interface_name=? AND address=? AND prefix_length=?
            """, hostId, interfaceName, address, prefixLength) == 1;
    }

    boolean lockPrefix(long id) {
        return !jdbc.queryForList("SELECT id FROM ipam_prefix WHERE id=? FOR UPDATE", Long.class, id).isEmpty();
    }

    boolean save(Entry entry, String original) {
        String parameter = postgres ? "CAST(? AS inet)" : "?";
        if (entry.id() == 0) {
            return jdbc.update("""
                INSERT INTO ipam_address (address, status, host_id, interface_name, description)
                VALUES (%s, ?, ?, ?, ?)
                """.formatted(parameter), entry.address(), entry.status(), entry.hostId(), entry.interfaceName(), entry.description()) == 1;
        }
        return jdbc.update("""
            UPDATE ipam_address SET address=%s, status=?, host_id=?, interface_name=?, description=? WHERE id=? AND address=%s
            """.formatted(parameter, parameter), entry.address(), entry.status(), entry.hostId(), entry.interfaceName(), entry.description(), entry.id(), original) == 1;
    }

    boolean delete(Entry entry) {
        String parameter = postgres ? "CAST(? AS inet)" : "?";
        return jdbc.update("DELETE FROM ipam_address WHERE id=? AND address=" + parameter,
            entry.id(), entry.address()) == 1;
    }
}
