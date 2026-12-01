package br.com.scriptping.ipam;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;

final class MimosaManagement {
    private static final String IPV4 = "[0-9]{1,3}(?:\\.[0-9]{1,3}){3}";
    private static final Pattern CURRENT_IP = current("IP Address");
    private static final Pattern CURRENT_MASK = current("(?:Netmask|Subnet Mask)");
    private static final Set<String> CONFIG_SECTIONS = Set.of("management", "managementip", "managementvlan",
        "vlanmanagement", "network", "networkconfig", "ipconfig", "ipsettings", "ipv4", "vlan");
    private static final Set<String> ENABLED = Set.of("1", "true", "on", "enabled");
    private static final Set<String> DISABLED = Set.of("0", "false", "off", "disabled");
    private static final Set<String> IP_KEYS = Set.of("localip", "localipaddr", "localipaddress", "managementip",
        "managementipaddress", "mgmtipaddr", "mgmtipaddress", "ipaddress", "ipaddr", "ip");
    private static final Set<String> MASK_KEYS = Set.of("localnetmask", "managementnetmask", "netmask",
        "subnetmask", "ipmask", "ipnetmask", "mgmtnetmask", "mask", "prefixlength");
    private static final Set<String> VLAN_MODE_KEYS = Set.of("managementvlanenable", "managementvlanenabled",
        "enablevlan", "vlanenable", "vlanenabled", "vlanmanagementenable", "vlanmanagementenabled", "mgmtvlanenable", "mgmtvlanenabled");
    private static final Set<String> VLAN_ID_KEYS = Set.of("managementvlanid", "vlanid", "vlanmanagementid", "mgmtvlanid");

    record Reading(EquipmentAddressReaders.Address address, boolean vlanRead) {}

    private MimosaManagement() {}

    static Reading read(JsonNode dashboard, String page) throws IOException {
        var runtime = new HashMap<String, String>();
        var configured = new HashMap<String, String>();
        if (dashboard != null) {
            readFields(runtime, dashboard.path("realtime").path("device_info"), "", 0);
            readFields(configured, dashboard.path("config"), "", 3);
        }
        var text = new StringBuilder();
        if (page != null) readPage(page, configured, text);
        String currentIp = match(CURRENT_IP, text);
        String currentMask = match(CURRENT_MASK, text);
        String runtimeIp = runtime.get("currentip");
        if (runtimeIp == null) runtimeIp = runtime.get("ip");
        String runtimeMask = runtime.get("currentmask");
        if (runtimeMask == null) runtimeMask = runtime.get("mask");
        String cidr = cidr(currentIp, currentMask);
        String activeIp = currentIp != null ? currentIp : runtimeIp;
        if (cidr == null && sameAddress(activeIp, runtimeIp)) cidr = cidr(runtimeIp, runtimeMask);
        if (cidr == null && sameAddress(activeIp, configured.get("currentip"))) {
            cidr = cidr(configured.get("currentip"), configured.get("currentmask"));
        }
        String configIp = configured.get("ip");
        if (cidr == null && sameAddress(activeIp, configIp)) {
            cidr = cidr(configIp, configured.get("mask"));
        }

        String mode = configured.getOrDefault("vlanmode", runtime.getOrDefault("vlanmode", "")).toLowerCase(Locale.ROOT);
        Integer vid = ENABLED.contains(mode) ? vlanId(configured.getOrDefault("vid", runtime.get("vid"))) : null;
        return new Reading(cidr == null ? null : new EquipmentAddressReaders.Address("Gerência", cidr, vid),
            DISABLED.contains(mode) || vid != null);
    }

    static Reading readConfigurationVlan(Reading reading, String configuration) {
        boolean inSection = false;
        String mode = "";
        Integer vid = null;
        for (String line : configuration.lines().toList()) {
            String field = line.strip();
            if (!inSection) {
                inSection = field.equalsIgnoreCase("<ManagementVLAN>");
            } else if (field.startsWith("<")) {
                break;
            } else {
                String[] pair = field.split("=", 2);
                if (pair.length != 2) continue;
                switch (key(pair[0])) {
                    case "enablevlan" -> mode = pair[1].strip();
                    case "vlanid" -> vid = vlanId(pair[1].strip());
                    default -> { /* Remote VLAN and local management bypass do not describe the management VID. */ }
                }
            }
        }
        if (DISABLED.contains(mode)) vid = null;
        else if (!ENABLED.contains(mode) || vid == null) return reading;
        var address = reading.address();
        return new Reading(new EquipmentAddressReaders.Address(address.name(), address.cidr(), vid), true);
    }

    private static void readFields(Map<String, String> values, JsonNode source, String section, int depth) {
        for (var field : source.properties()) {
            String name = key(field.getKey());
            var value = field.getValue();
            if (value.isValueNode()) {
                put(values, name, section, value.asText(""), false);
            } else if (depth > 0 && CONFIG_SECTIONS.contains(name)) {
                readFields(values, value, name, depth - 1);
            }
        }
    }

    private static void readPage(String page, Map<String, String> values, StringBuilder text) throws IOException {
        new ParserDelegator().parse(new StringReader(page), new HTMLEditorKit.ParserCallback() {
            @Override
            public void handleText(char[] data, int position) {
                text.append(data).append(' ');
            }

            @Override
            public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs, int position) {
                if (tag != HTML.Tag.INPUT) return;
                boolean checkbox = "checkbox".equals(attrs.getAttribute(HTML.Attribute.TYPE));
                Object value = checkbox ? (attrs.isDefined(HTML.Attribute.CHECKED) ? "1" : "0")
                    : attrs.getAttribute(HTML.Attribute.VALUE);
                if (value == null) return;
                for (var attribute : Set.of(HTML.Attribute.NAME, HTML.Attribute.ID)) {
                    Object name = attrs.getAttribute(attribute);
                    if (name != null) put(values, key(name.toString()), "", value.toString(), checkbox);
                }
            }
        }, true);
    }

    private static void put(Map<String, String> values, String name, String section, String value, boolean replace) {
        if (value.isBlank()) return;
        String field = switch (name) {
            case "currentip", "currentipaddr", "currentipaddress", "currentmanagementip" -> "currentip";
            case "currentnetmask", "currentsubnetmask", "currentmask", "currentprefixlength" -> "currentmask";
            default -> {
                boolean vlanSection = Set.of("managementvlan", "vlanmanagement", "vlan").contains(section);
                if (VLAN_MODE_KEYS.contains(name) || vlanSection && Set.of("enable", "enabled").contains(name)) yield "vlanmode";
                if (VLAN_ID_KEYS.contains(name) || vlanSection && "id".equals(name)) yield "vid";
                if (IP_KEYS.contains(name)) yield "ip";
                if (MASK_KEYS.contains(name)) yield "mask";
                yield null;
            }
        };
        if (field == null) return;
        if (replace) values.put(field, value.strip());
        else values.putIfAbsent(field, value.strip());
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Pattern current(String label) {
        return Pattern.compile("(?iU)\\b" + label + "\\s*:?\\s*Current\\s*:\\s*(" + IPV4 + "(?:/\\d{1,2})?)\\b");
    }

    private static String match(Pattern pattern, CharSequence text) {
        var match = pattern.matcher(text);
        return match.find() ? match.group(1) : null;
    }

    private static boolean sameAddress(String observed, String candidate) {
        return observed == null || candidate != null && observed.split("/", 2)[0].equals(candidate.split("/", 2)[0]);
    }

    private static String cidr(String ip, String mask) {
        if (ip == null) return null;
        try {
            String[] fields = ip.split("/", -1);
            var address = IpPrefix.addressOf(fields[0]);
            if (address.network().signum() == 0 || fields.length > 2) return null;
            String length = fields.length == 2 ? fields[1] : mask;
            if (length == null) return null;
            if (length.matches("[0-9]{1,3}") && Integer.parseInt(length) <= address.bits()) return fields[0] + "/" + length;
            if (address.bits() == 32 && length.matches(IPV4)) return EquipmentAddressReaders.withMask(fields[0], length);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return null;
    }

    private static Integer vlanId(String value) {
        if (value == null || !value.matches("[0-9]{1,4}")) return null;
        int vid = Integer.parseInt(value);
        return vid >= 1 && vid <= 4094 ? vid : null;
    }
}
