package br.com.scriptping.ipam;

import java.math.BigInteger;
import java.util.HexFormat;

record IpPrefix(int bits, BigInteger network, int length) {
    static IpPrefix parse(String cidr) {
        String[] parts = cidr.split("/", -1);
        if (parts.length != 2 || !parts[1].matches("[0-9]{1,3}")) {
            throw new IllegalArgumentException("Informe uma rede em formato CIDR.");
        }
        byte[] bytes = address(parts[0]);
        int bits = bytes.length * 8;
        int length = Integer.parseInt(parts[1]);
        if (length > bits) throw new IllegalArgumentException("Máscara CIDR inválida.");
        var ip = new BigInteger(1, bytes);
        var network = ip.shiftRight(bits - length).shiftLeft(bits - length);
        if (!network.equals(ip)) {
            throw new IllegalArgumentException("Use o endereço da rede: " + format(bits, network) + "/" + length + ".");
        }
        return new IpPrefix(bits, network, length);
    }

    static IpPrefix addressOf(String value) {
        byte[] bytes = address(value);
        return new IpPrefix(bytes.length * 8, new BigInteger(1, bytes), bytes.length * 8);
    }

    boolean contains(IpPrefix other) {
        return bits == other.bits && length <= other.length
            && other.network.shiftRight(bits - length).equals(network.shiftRight(bits - length));
    }

    BigInteger last() {
        return network.add(BigInteger.ONE.shiftLeft(bits - length)).subtract(BigInteger.ONE);
    }

    String addressText(BigInteger value) {
        return format(bits, value);
    }

    String canonical() {
        return format(bits, network) + "/" + length;
    }

    String gateway(String value) {
        byte[] bytes = address(value);
        var ip = new BigInteger(1, bytes);
        if (bytes.length * 8 != bits || !ip.shiftRight(bits - length).equals(network.shiftRight(bits - length))) {
            throw new IllegalArgumentException("O gateway precisa pertencer à rede informada.");
        }
        return format(bits, ip);
    }

    private static byte[] address(String value) {
        if (!value.contains(":")) return ipv4(value);
        if (value.contains(".")) {
            int end = value.lastIndexOf(':');
            byte[] tail = ipv4(value.substring(end + 1));
            var hex = HexFormat.of();
            value = value.substring(0, end + 1) + hex.formatHex(tail, 0, 2) + ":" + hex.formatHex(tail, 2, 4);
        }
        String[] halves = value.split("::", -1);
        String left = expand(halves[0]);
        if (halves.length == 1 && left.length() == 32) return HexFormat.of().parseHex(left);
        if (halves.length == 2) {
            String right = expand(halves[1]);
            int zeros = 32 - left.length() - right.length();
            if (zeros > 0) return HexFormat.of().parseHex(left + "0".repeat(zeros) + right);
        }
        throw invalidAddress();
    }

    private static String expand(String value) {
        if (value.isEmpty()) return "";
        var hex = new StringBuilder();
        for (String part : value.split(":", -1)) {
            if (!part.matches("[0-9a-fA-F]{1,4}")) throw invalidAddress();
            hex.append("0".repeat(4 - part.length())).append(part);
        }
        return hex.toString();
    }

    private static byte[] ipv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) throw invalidAddress();
        byte[] bytes = new byte[4];
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) throw invalidAddress();
            int octet = Integer.parseInt(parts[i]);
            if (octet > 255) throw invalidAddress();
            bytes[i] = (byte) octet;
        }
        return bytes;
    }

    private static IllegalArgumentException invalidAddress() {
        return new IllegalArgumentException("Informe um endereço IPv4 ou IPv6 válido.");
    }

    private static String format(int bits, BigInteger number) {
        if (bits == 32) {
            long ip = number.longValue();
            return "%d.%d.%d.%d".formatted(ip >>> 24, ip >>> 16 & 255, ip >>> 8 & 255, ip & 255);
        }
        String[] groups = new String[8];
        int bestStart = 0, bestLength = 0, start = 0, length = 0;
        for (int i = 0; i < groups.length; i++) {
            int word = number.shiftRight((7 - i) * 16).intValue() & 0xffff;
            groups[i] = Integer.toHexString(word);
            if (word != 0) {
                length = 0;
                continue;
            }
            if (length == 0) start = i;
            if (++length > bestLength) {
                bestStart = start;
                bestLength = length;
            }
        }
        if (bestLength < 2) return String.join(":", groups);
        return String.join(":", java.util.Arrays.copyOfRange(groups, 0, bestStart)) + "::"
            + String.join(":", java.util.Arrays.copyOfRange(groups, bestStart + bestLength, 8));
    }
}
