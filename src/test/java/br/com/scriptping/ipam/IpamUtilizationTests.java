package br.com.scriptping.ipam;

import java.math.BigInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class IpamUtilizationTests {
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        0    | normal   | 0,00%
        70000| normal   | 70,00%
        70001| high     | 70,00%
        90000| high     | 90,00%
        90001| critical | 90,00%
        100000| critical | 100,00%
        """)
    void appliesThresholdsBeforeRoundingTheLabel(long occupied, String color, String label) {
        var meter = new IpamUtilization(BigInteger.valueOf(occupied), BigInteger.valueOf(100_000), "Ocupação");
        assertThat(meter.color()).isEqualTo(color);
        assertThat(meter.label()).isEqualTo(label);
    }
}
