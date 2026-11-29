package br.com.scriptping.ipam;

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
        String query = postgres
            ? "SELECT id, host(address), status, host_id, interface_name, description FROM ipam_address WHERE address <<= CAST(? AS inet)"
            : "SELECT id, address, status, host_id, interface_name, description FROM ipam_address";
        return jdbc.query(query, (rs, row) -> new Entry(rs.getLong(1), rs.getString(2), rs.getString(3),
            rs.getString(4), rs.getString(5), rs.getString(6)),
            postgres ? new Object[]{network.canonical()} : new Object[0]);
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
