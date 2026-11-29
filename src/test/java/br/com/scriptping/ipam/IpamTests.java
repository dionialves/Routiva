package br.com.scriptping.ipam;

import br.com.scriptping.hosts.HostRepository;
import br.com.scriptping.hosts.ManagedHost;
import br.com.scriptping.maps.MapZabbixReadings;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:ipam;DB_CLOSE_DELAY=-1", "spring.datasource.username=sa", "spring.datasource.password=",
    "collector.enabled=false", "zabbix.url=", "zabbix.username=", "zabbix.password="
})
@AutoConfigureMockMvc
@Transactional
class IpamTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired HostRepository hosts;
    @MockitoBean MapZabbixReadings interfaces;

    @Test
    @WithMockUser(roles = "ADMIN")
    void documentsVlanNetworksAndEquipment() throws Exception {
        String vlan = """
            {"vid":"238","domain":"Backbone","name":"PPPoE Norte","purpose":"PPPOE","status":"ACTIVE"}
            """;
        write("/api/ipam/vlans", vlan, 204);
        write("/api/ipam/vlans", vlan.replace("Backbone", "BACKBONE"), 409);
        write("/api/ipam/vlans", vlan.replace("Backbone", "Rede isolada"), 204);
        long id = jdbc.queryForObject("SELECT id FROM ipam_vlan WHERE domain='backbone'", Long.class);
        String path = "/api/ipam/vlans/" + id;

        String prefix = """
            {"cidr":"2001:DB8:0000::/48","gateway":"2001:db8::1","vlanId":"%d",
             "name":"Bloco Norte","purpose":"PPPOE","status":"ACTIVE"}
            """.formatted(id);
        write("/api/ipam/prefixes", prefix, 204);
        write("/api/ipam/prefixes", prefix.replace("2001:DB8:0000::/48", "2001:db8::/48"), 409);
        write("/api/ipam/prefixes", prefix.replace("2001:db8::1", "2001:db9::1"), 400);
        write("/api/ipam/prefixes", """
            {"cidr":"10.20.8.0/24","name":"Gerência","purpose":"MANAGEMENT","status":"ACTIVE","vlanId":null}
            """, 204);

        hosts.put(new ManagedHost("321", "sw-norte", "Switch Norte", List.of(), List.of(), null,
            "192.0.2.3", "", true, "161", 2, "", true, null, true, 0, 0, "", ""));
        when(interfaces.discover("321", true)).thenReturn(List.of(Map.of("name", "sfp1")));
        mvc.perform(get("/api/ipam/interfaces/321")).andExpect(status().isOk()).andExpect(jsonPath("$[0]").value("sfp1"));
        String membership = """
            {"hostId":"321","interfaceName":"sfp1","mode":"TAGGED","description":"Uplink"}
            """;
        write(path + "/interfaces", membership, 204);
        write(path + "/interfaces", membership, 409);
        mvc.perform(delete(path).with(csrf())).andExpect(status().isConflict());
        mvc.perform(delete("/api/ipam/prefixes/" + prefixId("2001:db8::/48")).with(csrf()))
            .andExpect(status().isConflict());

        assertThat(page("/ipam/redes")).contains("10.20.8.0/24", "2001:db8::/48", "id=\"ipam-dialog\"");
        assertThat(page("/ipam/vlans")).contains("PPPoE Norte", "backbone", "rede isolada");
        assertThat(page("/ipam/vlans/" + id)).contains("Switch Norte", "Tagged", "2001:db8::/48",
            "href=\"/ipam/vlans\">VLANs</a>", "<span aria-current=\"page\">VLAN 238</span>",
            "id=\"ipam-linked-rows\"", "id=\"ipam-host\"");
        long membershipId = jdbc.queryForObject("SELECT id FROM ipam_vlan_interface WHERE vlan_id=?", Long.class, id);
        write(path + "/interfaces", membership.replace("\"TAGGED\"", "\"UNTAGGED\"").replace("{", "{\"id\":" + membershipId + ","), 204);
        assertThat(page("/ipam/vlans/" + id)).contains("Untagged");
        mvc.perform(delete(path + "/interfaces/" + membershipId).with(csrf())).andExpect(status().isNoContent());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rendersNearestParentsAndCountsOnlyDirectChildrenInAllocation() throws Exception {
        for (String cidr : List.of("10.0.0.0/8", "10.20.0.0/16", "10.20.1.0/24", "10.20.2.0/24", "2001:db8::/32", "2001:db8:1::/48")) {
            write("/api/ipam/prefixes", """
                {"cidr":"%s","name":"Rede","purpose":"MANAGEMENT","status":"ACTIVE"}
                """.formatted(cidr), 204);
        }
        long middle = jdbc.queryForObject("SELECT id FROM ipam_prefix WHERE cidr='10.20.0.0/16'", Long.class);
        long root = jdbc.queryForObject("SELECT id FROM ipam_prefix WHERE cidr='10.0.0.0/8'", Long.class);
        long leaf = jdbc.queryForObject("SELECT id FROM ipam_prefix WHERE cidr='10.20.1.0/24'", Long.class);
        write("/api/ipam/prefixes/" + leaf + "/addresses", """
            {"address":"10.20.1.1/24","state":"USED"}
            """, 204);
        write("/api/ipam/prefixes/" + leaf + "/addresses", """
            {"address":"10.20.1.2/24","state":"RESERVED"}
            """, 204);
        String detailPath = "/ipam/redes/" + root;
        assertThat(page("/ipam/redes"))
            .contains("data-parent=\"" + middle + "\"", "0,79%", "Container", "Subprefixos", "IPs utilizáveis", "Utilização", "href=\"" + detailPath + "\"")
            .contains("Descrição</th>", "Em uso</span>", "aria-sort=\"ascending\"")
            .doesNotContain("id=\"ipam-summary\"", "ipam-prefix-menu-trigger");
        assertThat(page(detailPath))
            .contains("Detalhes do prefixo", "0,39% em subprefixos", "0,78%", "Subprefixos", "IP Addresses", "data-ipam-edit=\"prefix\"", "Add IP Address", "Add Prefixo", "data-ipam-delete-prefix",
                "href=\"/ipam/redes/" + middle + "\"", "10.20.1.0/24", "ipam-tree-toggle",
                "id=\"ipam-prefix-pagination\"", "Alocação em subprefixos", "Endereços IP utilizados ou reservados")
            .doesNotContain("2001:db8:1::/48", ">Nome</th>", "ipam-prefix-menu-trigger", "aria-label=\"Ações\"");
        assertThat(page("/ipam/redes/" + leaf)).containsPattern(
            "(?s)<nav class=\"system-breadcrumb\".*?>.*?href=\"/ipam\">IPAM</a>"
                + ".*?href=\"/ipam/redes\">Prefixos</a>.*?href=\"" + detailPath + "\">10\\.0\\.0\\.0/8</a>"
                + ".*?href=\"/ipam/redes/" + middle + "\">10\\.20\\.0\\.0/16</a>"
                + ".*?<span aria-current=\"page\">10\\.20\\.1\\.0/24</span>.*?</nav>");
        assertThat(page(detailPath + "?aba=ips"))
            .contains("IP Address</th>", "Status</th>", "Host</th>", "Interface</th>", "Descrição</th>", "id=\"ipam-address-rows\"", "IPs disponíveis")
            .doesNotContain("id=\"ipam-tree-rows\"");
        mvc.perform(get("/ipam/redes/0")).andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rendersOnlyOneClosedEditorAndNoUnrelatedTableFragments() throws Exception {
        String html = page("/ipam/redes");
        assertThat(html.split("id=\"ipam-form\"", -1)).hasSize(2);
        assertThat(html.split("id=\"ipam-tree-rows\"", -1)).hasSize(2);
        assertThat(html).containsPattern("(?s)<dialog[^>]*id=\"ipam-dialog\"[^>]*>.*id=\"ipam-form\".*?</dialog>")
            .doesNotContainPattern("<dialog[^>]*\\sopen(?:\\s|=|>)")
            .doesNotContain("Domínio L2</th>", "Observação</th>", "Gateway</th>");
    }

    @Test
    @WithMockUser
    void allowsConsultationAndRejectsWritesForRegularUsers() throws Exception {
        assertThat(page("/ipam/redes")).contains("Prefixos").doesNotContain("id=\"ipam-dialog\"");
        jdbc.update("INSERT INTO ipam_prefix (cidr, purpose, status, description) VALUES ('10.20.0.0/16', 'MANAGEMENT', 'ACTIVE', '')");
        jdbc.update("INSERT INTO ipam_prefix (cidr, purpose, status, description) VALUES ('10.20.1.0/24', 'MANAGEMENT', 'ACTIVE', '')");
        assertThat(page("/ipam/redes/" + prefixId("10.20.0.0/16")))
            .contains("0,00%")
            .doesNotContain("data-ipam-edit", "data-ipam-delete-prefix", "ipam-prefix-menu-trigger");
        write("/api/ipam/prefixes", "{}", 403);
        mvc.perform(delete("/api/ipam/vlans/1").with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void savesPrefixEditorFieldsAndResolvesTheNearestParent() throws Exception {
        write("/api/ipam/prefixes", """
            {"cidr":"10.20.0.0/16","status":"ACTIVE"}
            """, 204);
        write("/api/ipam/prefixes", """
            {"cidr":"10.20.1.0/24","status":"ACTIVE","purpose":"Enlaces",
             "allUsable":true,"fullyUtilized":true}
            """, 204);
        long id = jdbc.queryForObject("SELECT id FROM ipam_prefix WHERE cidr='10.20.1.0/24'", Long.class);
        mvc.perform(get("/api/ipam/prefixes/parent").param("cidr", "10.20.1.0/25"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.cidr").value("10.20.1.0/24"));
        mvc.perform(get("/api/ipam/prefixes/parent").param("cidr", "10.20.1.0/25").param("id", Long.toString(id)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.cidr").value("10.20.0.0/16"));

        String path = "/ipam/redes/" + id;
        assertThat(page(path)).contains("Enlaces", "256", "100% de ocupação integral", "data-all-usable=\"true\"", "data-fully-utilized=\"true\"")
            .doesNotContain("name=\"gateway\"", "name=\"name\"", "name=\"allUsable\"", "name=\"fullyUtilized\"");
        write("/api/ipam/prefixes", """
            {"id":%d,"cidr":"10.20.1.0/24","status":"ACTIVE","purpose":"Enlaces","description":"Editado"}
            """.formatted(id), 204);
        assertThat(page(path)).contains("Editado", "data-all-usable=\"true\"", "data-fully-utilized=\"true\"");
        write("/api/ipam/prefixes", """
            {"id":%d,"cidr":"10.20.1.0/24","status":"ACTIVE","purpose":"Enlaces",
             "allUsable":false,"fullyUtilized":false}
            """.formatted(id), 204);
        assertThat(page(path)).contains("254", "data-all-usable=\"false\"", "data-fully-utilized=\"false\"");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void blocksPrefixDeletionWhileDependenciesExist() throws Exception {
        createPrefix("10.20.0.0/16");
        createPrefix("10.20.1.0/24");
        String parent = "/api/ipam/prefixes/" + prefixId("10.20.0.0/16");
        String child = "/api/ipam/prefixes/" + prefixId("10.20.1.0/24");
        mvc.perform(delete(parent).with(csrf())).andExpect(status().isConflict());
        write(child + "/addresses", """
            {"address":"10.20.1.5","state":"USED"}
            """, 204);
        mvc.perform(delete(child).with(csrf())).andExpect(status().isConflict());

        createPrefix("192.0.2.0/24");
        String empty = "/api/ipam/prefixes/" + prefixId("192.0.2.0/24");
        mvc.perform(delete(empty).with(csrf())).andExpect(status().isNoContent());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void derivesAddressesFromLocalInventoryAndPreservesReservations() throws Exception {
        createPrefix("10.20.1.0/24");
        long id = prefixId("10.20.1.0/24");
        String path = "/ipam/redes/" + id + "?aba=ips";
        String api = "/api/ipam/prefixes/" + id + "/addresses";
        var host = new ManagedHost("800", "rt-pop", "RT POP", List.of(), List.of(), "42", "10.20.1.1",
            "", true, "161", 2, "", false, null, true, 0, 0, "", "");
        hosts.put(host);
        hosts.raw(host.id(), new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
            {"interfaces":[{"interfaceid":"42","ip":"10.20.1.1"},{"interfaceid":"43","ip":"10.20.1.10"}]}
            """));
        write(api, """
            {"address":"10.20.1.5/24","state":"RESERVED","first":"10.20.1.2","last":"10.20.1.9","description":"Enlace"}
            """, 204);
        assertThat(page(path)).contains("RT POP", "10.20.1.1/24", "10.20.1.10/24", "10.20.1.5/24", "Zabbix #42", "Zabbix #43",
            "10.20.1.2 – 10.20.1.4", "10.20.1.6 – 10.20.1.9", "Enlace",
            "data-ipam-host-link=\"800\"", "data-ipam-host-address=\"10.20.1.1\"",
            "href=\"/incidentes?hostId=800\"", "id=\"host-dialog\"")
            .doesNotContain("data-ipam-host-address=\"10.20.1.10\"");
        String reservedList = page(path + "&status=RESERVED&modo=individual");
        assertThat(reservedList).contains("data-total=\"1\"", "10.20.1.5/24").doesNotContain("10.20.1.10/24");
        write(api, """
            {"address":"10.20.1.20","state":"USED","first":"10.20.1.2","last":"10.20.1.9"}
            """, 400);
        write(api, """
            {"address":"10.20.1.255","state":"USED"}
            """, 400);
        write(api, """
            {"address":"10.20.1.1","state":"RESERVED"}
            """, 409);
        write(api, """
            {"address":"10.20.1.1","original":"10.20.1.1","state":"USED","hostId":"800","locked":true,"description":"Roteador"}
            """, 204);
        write(api, """
            {"address":"10.20.1.8","original":"10.20.1.10","state":"USED","hostId":"800","locked":true}
            """, 409);
        hosts.put(new ManagedHost("801", "sw-pop", "SW POP", List.of(), List.of(), "", "10.20.1.5",
            "", true, "161", 2, "", true, null, true, 0, 0, "", ""));
        assertThat(page(path + "&status=CONFLICT")).contains("10.20.1.5/24", "SW POP", "Enlace");
        assertThat(jdbc.queryForObject("SELECT status FROM ipam_address WHERE address='10.20.1.5'", String.class))
            .isEqualTo("RESERVED");
        long record = jdbc.queryForObject("SELECT id FROM ipam_address WHERE address='10.20.1.5'", Long.class);
        write(api, """
            {"id":%d,"original":"10.20.1.5","address":"10.20.1.7","state":"RESERVED"}
            """.formatted(record), 204);
        mvc.perform(delete(api + "/" + record).with(csrf())).andExpect(status().isNoContent());
        assertThat(page(path)).contains("10.20.1.5/24", "SW POP", "Roteador").doesNotContain("10.20.1.7/24");
        org.mockito.Mockito.verifyNoInteractions(interfaces);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void paginatesLargeNetworksAndUsesTheMostSpecificSubnetBoundaries() throws Exception {
        createPrefix("10.0.0.0/8");
        createPrefix("10.0.0.0/24");
        createPrefix("10.0.1.0/31");
        createPrefix("2001:db8::/32");
        String root = "/ipam/redes/" + prefixId("10.0.0.0/8") + "?aba=ips";
        assertThat(page(root)).contains("10.0.0.1 – 10.0.0.254", "10.0.1.0 – 10.0.1.1");
        assertThat(page(root + "&modo=individual&pagina=335545"))
            .contains("10.255.255.254/8", "data-page=\"335545\"");
        String ipv6 = "/ipam/redes/" + prefixId("2001:db8::/32") + "?aba=ips&modo=individual";
        assertThat(page(ipv6 + "&pagina=999999999999999999999999999999"))
            .contains("2001:db8:ffff:ffff:ffff:ffff:ffff:ffff/32", "data-total=\"79228162514264337593543950336\"");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ipam_address", Integer.class)).isZero();
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void sortsAddressSpansBeforePagination() throws Exception {
        createPrefix("10.20.0.0/16");
        long id = prefixId("10.20.0.0/16");
        String path = "/ipam/redes/" + id + "?aba=ips";
        String api = "/api/ipam/prefixes/" + id + "/addresses";
        write(api, """
            {"address":"10.20.0.2","state":"USED"}
            """, 204);
        write(api, """
            {"address":"10.20.0.10","state":"RESERVED"}
            """, 204);

        assertThat(page(path)).contains("data-total=\"5\"", ">10.20.0.1</small>", "class=\"ipam-state-USED\">Em uso</span>")
            .doesNotContain("10.20.0.1 – 10.20.0.1");
        assertThat(page(path + "&modo=individual&decrescente=true&pagina=2"))
            .contains("aria-sort=\"descending\"", "data-page=\"2\"", "10.20.255.204/16")
            .doesNotContain("10.20.255.205/16");
        assertThat(page(path + "&modo=individual&coluna=1&decrescente=true"))
            .containsPattern("(?s)>10\\.20\\.0\\.10/16</button>.*?>10\\.20\\.0\\.2/16</button>")
            .contains("data-total=\"65534\"");
        assertThat(page(path + "&modo=individual&status=RESERVED&pagina=2"))
            .contains("data-page=\"1\"", "data-total=\"1\"", ">10.20.0.10/16</button>")
            .doesNotContain(">10.20.0.2/16</button>");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void appliesPoolHostAndFullyUtilizedPrefixRules() throws Exception {
        write("/api/ipam/prefixes", """
            {"cidr":"198.51.100.0/30","status":"ACTIVE","allUsable":true}
            """, 204);
        long pool = prefixId("198.51.100.0/30");
        write("/api/ipam/prefixes/" + pool + "/addresses", """
            {"address":"198.51.100.0","state":"RESERVED"}
            """, 204);
        assertThat(page("/ipam/redes/" + pool + "?aba=ips")).contains("198.51.100.0/30")
            .doesNotContain("25,00%");

        createPrefix("198.51.100.4/32");
        long single = prefixId("198.51.100.4/32");
        assertThat(page("/ipam/redes/" + single + "?aba=ips"))
            .contains("1 IP disponível", "data-address=\"198.51.100.4/32\"");

        write("/api/ipam/prefixes", """
            {"cidr":"198.51.100.8/31","status":"ACTIVE","fullyUtilized":true}
            """, 204);
        long full = prefixId("198.51.100.8/31");
        assertThat(page("/ipam/redes/" + full + "?aba=ips&modo=individual"))
            .contains("198.51.100.8/31", "198.51.100.9/31")
            .doesNotContain("100,00%");
        write("/api/ipam/prefixes/" + full + "/addresses", """
            {"address":"198.51.100.8","state":"RESERVED"}
            """, 409);
    }

    private void createPrefix(String cidr) throws Exception {
        write("/api/ipam/prefixes", """
            {"cidr":"%s","status":"ACTIVE"}
            """.formatted(cidr), 204);
    }

    private long prefixId(String cidr) {
        return jdbc.queryForObject("SELECT id FROM ipam_prefix WHERE cidr=?", Long.class, cidr);
    }

    private String page(String path) throws Exception {
        return mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    }

    private void write(String path, String json, int responseStatus) throws Exception {
        mvc.perform(post(path).with(csrf()).contentType("application/json").content(json))
            .andExpect(status().is(responseStatus));
    }
}
