package br.com.scriptping.ipam;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;

record IpamUtilization(BigInteger occupied, BigInteger total, String basis) {
    public boolean available() {
        return total.signum() > 0;
    }

    public BigDecimal percent() {
        // IPv6 has at most 2^128 addresses. Keep sub-percent precision for the meter and sorting.
        return new BigDecimal(occupied).movePointRight(2).divide(new BigDecimal(total), 40, RoundingMode.HALF_UP)
            .stripTrailingZeros();
    }

    public String color() {
        var scaled = occupied.multiply(BigInteger.valueOf(100));
        if (scaled.compareTo(total.multiply(BigInteger.valueOf(90))) > 0) return "critical";
        if (scaled.compareTo(total.multiply(BigInteger.valueOf(70))) > 0) return "high";
        return "normal";
    }

    public String label() {
        var format = NumberFormat.getNumberInstance(Locale.forLanguageTag("pt-BR"));
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(percent()) + "%";
    }

    public String tooltip() {
        var format = NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR"));
        return basis + " · " + format.format(occupied) + " de " + format.format(total) + " endereços";
    }
}
