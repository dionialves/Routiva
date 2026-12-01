package br.com.scriptping.ipam;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Repository;

@Repository
@DependsOnDatabaseInitialization
class IpamRepository {
    record Vlan(long id, int vid, String domain, String name, String purpose, String status, String description) {}
    record Prefix(long id, String cidr, String purpose, String status, String gateway, Long vlanId, String description, boolean allUsable, boolean fullyUtilized) {}
    record Membership(long id, String hostId, String interfaceName, String mode, String description) {}

    private final JdbcTemplate jdbc;
    private final boolean postgres;

    IpamRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        postgres = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection ->
            "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())));
        // Upgrade legacy text columns after schema.sql. H2 keeps the text schema used by tests.
        if (postgres) jdbc.execute("""
            DO $$
            BEGIN
                PERFORM pg_advisory_xact_lock(747211581);
                IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'ipam_prefix'::regclass
                           AND attname = 'cidr' AND atttypid <> 'cidr'::regtype) THEN
                    ALTER TABLE ipam_prefix ALTER COLUMN cidr TYPE cidr USING cidr::cidr,
                        ALTER COLUMN gateway TYPE inet USING gateway::inet;
                END IF;
                IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'ipam_address'::regclass
                           AND attname = 'address' AND atttypid <> 'inet'::regtype) THEN
                    ALTER TABLE ipam_address ALTER COLUMN address TYPE inet USING address::inet;
                END IF;
                CREATE INDEX IF NOT EXISTS ipam_address_containment_idx
                    ON ipam_address USING gist (address inet_ops);
                CREATE INDEX IF NOT EXISTS ipam_prefix_containment_idx
                    ON ipam_prefix USING gist ((cidr::inet) inet_ops);
            END;
            $$;
            """);
    }

    boolean postgres() { return postgres; }

    List<Vlan> vlans() {
        return jdbc.query("SELECT * FROM ipam_vlan ORDER BY domain, vid", (rs, n) ->
            new Vlan(rs.getLong("id"), rs.getInt("vid"), rs.getString("domain"), rs.getString("name"),
                rs.getString("purpose"), rs.getString("status"), rs.getString("description")));
    }

    List<Prefix> prefixes(Long vlanId) {
        String sql = "SELECT * FROM ipam_prefix" + (vlanId == null ? "" : " WHERE vlan_id=?") + " ORDER BY cidr";
        return jdbc.query(sql, (rs, n) -> new Prefix(rs.getLong("id"), rs.getString("cidr"),
            rs.getString("purpose"), rs.getString("status"), gatewayText(rs.getString("gateway")), rs.getObject("vlan_id", Long.class),
            rs.getString("description"), rs.getBoolean("all_usable"), rs.getBoolean("fully_utilized")), vlanId == null ? new Object[0] : new Object[]{vlanId});
    }

    List<String> prefixPurposes() {
        return jdbc.queryForList("SELECT DISTINCT purpose FROM ipam_prefix WHERE purpose <> '' ORDER BY purpose", String.class);
    }

    record Parent(long childId, long parentId) {}

    List<Parent> prefixParents(List<Prefix> prefixes) {
        if (!postgres) return PrefixTree.localParents(prefixes);
        return jdbc.query("""
            SELECT child.id, parent.id
            FROM ipam_prefix child
            JOIN LATERAL (
                SELECT candidate.id FROM ipam_prefix candidate
                WHERE candidate.cidr::inet >> child.cidr::inet
                ORDER BY masklen(candidate.cidr) DESC LIMIT 1
            ) parent ON TRUE
            """, (rs, n) -> new Parent(rs.getLong(1), rs.getLong(2)));
    }

    List<Membership> memberships(long vlanId) {
        return jdbc.query("SELECT * FROM ipam_vlan_interface WHERE vlan_id=? ORDER BY host_id, interface_name",
            (rs, n) -> new Membership(rs.getLong("id"), rs.getString("host_id"), rs.getString("interface_name"),
                rs.getString("mode"), rs.getString("description")), vlanId);
    }

    record InterfaceKey(String hostId, String interfaceName) {}
    record InterfaceVlan(InterfaceKey key, long id, int vid, String name) {}

    List<InterfaceVlan> interfaceVlans() {
        return jdbc.query("""
            SELECT membership.host_id, membership.interface_name, vlan.id, vlan.vid, vlan.name
            FROM ipam_vlan_interface membership
            JOIN ipam_vlan vlan ON vlan.id = membership.vlan_id
            ORDER BY vlan.vid, vlan.id
            """, (rs, row) -> new InterfaceVlan(new InterfaceKey(rs.getString(1), rs.getString(2)),
                rs.getLong(3), rs.getInt(4), rs.getString(5)));
    }

    boolean save(Vlan vlan) {
        Object[] fields = {vlan.vid(), vlan.domain(), vlan.name(), vlan.purpose(), vlan.status(), vlan.description()};
        if (vlan.id() == 0) {
            return jdbc.update("INSERT INTO ipam_vlan (vid, domain, name, purpose, status, description) VALUES (?,?,?,?,?,?)", fields) == 1;
        }
        return jdbc.update("UPDATE ipam_vlan SET vid=?, domain=?, name=?, purpose=?, status=?, description=? WHERE id=?",
            vlan.vid(), vlan.domain(), vlan.name(), vlan.purpose(), vlan.status(), vlan.description(), vlan.id()) == 1;
    }

    boolean save(Prefix prefix, boolean preserveGateway, Boolean allUsable, Boolean fullyUtilized) {
        if (prefix.id() == 0) {
            return jdbc.update("""
                INSERT INTO ipam_prefix (cidr, purpose, status, gateway, vlan_id, description, all_usable, fully_utilized)
                VALUES (%s,?,?,%s,?,?,?,?)
                """.formatted(cidrParameter(), gatewayParameter()), prefix.cidr(), prefix.purpose(), prefix.status(), prefix.gateway(), prefix.vlanId(),
                prefix.description(), prefix.allUsable(), prefix.fullyUtilized()) == 1;
        }
        return jdbc.update("""
            UPDATE ipam_prefix SET cidr=%s, purpose=?, status=?, gateway=CASE WHEN ? THEN gateway ELSE %s END,
                vlan_id=?, description=?, all_usable=COALESCE(?, all_usable), fully_utilized=COALESCE(?, fully_utilized) WHERE id=?
            """.formatted(cidrParameter(), gatewayParameter()), prefix.cidr(), prefix.purpose(), prefix.status(), preserveGateway,
            prefix.gateway(), prefix.vlanId(), prefix.description(), allUsable, fullyUtilized, prefix.id()) == 1;
    }

    private static String gatewayText(String gateway) {
        return gateway == null ? null : gateway.split("/", 2)[0];
    }

    private String cidrParameter() {
        return postgres ? "CAST(? AS cidr)" : "?";
    }

    private String gatewayParameter() {
        return postgres ? "CAST(? AS inet)" : "?";
    }

    boolean save(long vlanId, Membership membership) {
        if (membership.id() == 0) {
            return jdbc.update("""
                INSERT INTO ipam_vlan_interface (vlan_id, host_id, interface_name, mode, description) VALUES (?,?,?,?,?)
                """, vlanId, membership.hostId(), membership.interfaceName(), membership.mode(), membership.description()) == 1;
        }
        return jdbc.update("""
            UPDATE ipam_vlan_interface SET host_id=?, interface_name=?, mode=?, description=? WHERE vlan_id=? AND id=?
            """, membership.hostId(), membership.interfaceName(), membership.mode(), membership.description(), vlanId,
            membership.id()) == 1;
    }

    boolean deleteVlan(long id) {
        return jdbc.update("DELETE FROM ipam_vlan WHERE id=?", id) == 1;
    }

    boolean deletePrefix(long id) {
        return jdbc.update("DELETE FROM ipam_prefix WHERE id=?", id) == 1;
    }

    boolean deleteMembership(long vlanId, long id) {
        return jdbc.update("DELETE FROM ipam_vlan_interface WHERE vlan_id=? AND id=?", vlanId, id) == 1;
    }
}
