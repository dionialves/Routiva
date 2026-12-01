package br.com.scriptping.ipam;

import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class IpamDiscoveryRules {
    enum Operator {
        PATTERN, EQUALS, NOT_EQUALS, CONTAINS, NOT_CONTAINS, STARTS_WITH, ENDS_WITH
    }

    record Rule(Operator operator, String value) {
        boolean matches(String name) {
            return switch (operator) {
                case PATTERN -> matchesPattern(name, value);
                case EQUALS -> name.equals(value);
                case NOT_EQUALS -> !name.equals(value);
                case CONTAINS -> name.contains(value);
                case NOT_CONTAINS -> !name.contains(value);
                case STARTS_WITH -> name.startsWith(value);
                case ENDS_WITH -> name.endsWith(value);
            };
        }
    }

    private final JdbcTemplate jdbc;

    IpamDiscoveryRules(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Configuration(long revision, List<Rule> rules) {
        boolean excludes(String name) {
            return rules.stream().anyMatch(rule -> rule.matches(name));
        }
    }

    Configuration configuration() {
        return jdbc.query("""
            SELECT settings.revision, rule.operator, rule.operand
            FROM ipam_discovery_settings settings
            LEFT JOIN ipam_discovery_rule rule ON TRUE
            WHERE settings.id = 1
            ORDER BY rule.id
            """, rs -> {
                if (!rs.next()) throw new IllegalStateException("Configuração de escaneamento ausente.");
                long revision = rs.getLong("revision");
                // Earlier versions allowed identical rules. Expose each comparison once.
                var rules = new LinkedHashSet<Rule>();
                do {
                    String operator = rs.getString("operator");
                    if (operator != null) {
                        rules.add(new Rule(Operator.valueOf(operator), rs.getString("operand")));
                    }
                } while (rs.next());
                return new Configuration(revision, List.copyOf(rules));
            });
    }

    @Transactional
    boolean save(long revision, List<Rule> rules) {
        if (jdbc.update("""
            UPDATE ipam_discovery_settings SET revision = revision + 1
            WHERE id = 1 AND revision = ?
            """, revision) == 0) {
            return false;
        }
        if (!configuration().rules().equals(rules)) {
            jdbc.update("DELETE FROM ipam_discovery_rule");
            jdbc.batchUpdate("INSERT INTO ipam_discovery_rule (operator, operand) VALUES (?, ?)",
                rules.stream().map(rule -> new Object[] {rule.operator().name(), rule.value()}).toList());
        }
        return true;
    }

    static boolean matchesPattern(String name, String pattern) {
        // Each position says whether the pattern processed so far matches that prefix of the name.
        boolean[] matches = new boolean[name.length() + 1];
        matches[0] = true;
        for (int index = 0; index < pattern.length(); index++) {
            char character = pattern.charAt(index);
            if (character == '*') {
                for (int length = 1; length < matches.length; length++) {
                    matches[length] |= matches[length - 1];
                }
            } else {
                for (int length = name.length(); length > 0; length--) {
                    matches[length] = matches[length - 1] && name.charAt(length - 1) == character;
                }
                matches[0] = false;
            }
        }
        return matches[name.length()];
    }
}
