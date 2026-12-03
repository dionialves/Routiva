package br.com.scriptping.swos;

import br.com.scriptping.equipment.EquipmentProvider.Connection;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpVersion;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

@Component
public class SwosHttp {
    public static final String MANUFACTURER = "MikroTik SwOS";
    private static final int READ_TIMEOUT = 10;
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final Pattern SWOS_VALUE = Pattern.compile("'[^']*'|0x([0-9a-fA-F]+)");
    private static final JsonMapper MAPPER = JsonMapper.builder()
        .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES, JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES)
        .build();

    public record Management(String address, Integer vid) {}

    public static class AuthenticationRejected extends IOException {}

    public Management management(String address, Connection credentials) throws IOException {
        return parseManagement(readObject(address, credentials, "/sys.b"));
    }

    static Management parseManagement(JsonNode system) throws IOException {
        long current = ipv4Value(system.path("cip"));
        long ip = current == 0 ? ipv4Value(system.path("ip")) : current;
        if (ip == 0) throw new IOException("O SwOS não informou um IPv4 de gerência válido.");

        // Allow From VLAN restricts management to incoming frames on this VLAN when set.
        int vlan = system.path("avln").asInt();
        return new Management("%d.%d.%d.%d".formatted(ip & 255, ip >>> 8 & 255, ip >>> 16 & 255, ip >>> 24),
            vlan > 0 && vlan <= 4094 ? vlan : null);
    }

    public List<String> interfaces(String address, Connection credentials) throws IOException {
        return parseInterfaces(readObject(address, credentials, "/link.b"));
    }

    static List<String> parseInterfaces(JsonNode link) throws IOException {
        JsonNode names = link.path("nm");
        if (!names.isArray() || names.isEmpty()) throw new IOException("O SwOS não informou os nomes das portas.");

        var ports = new ArrayList<String>();
        for (JsonNode name : names) {
            if (!name.isTextual()) throw new IOException("Nome de porta inválido na resposta do SwOS.");
            try {
                ports.add(new String(HexFormat.of().parseHex(name.textValue()), StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ex) {
                throw new IOException("Nome de porta inválido na resposta do SwOS.", ex);
            }
        }
        return List.copyOf(ports);
    }

    public byte[] backup(String address, Connection credentials, Runnable connected, int timeoutSeconds) throws IOException {
        management(address, credentials);
        connected.run();
        byte[] data = get(address, credentials, "/backup.swb", timeoutSeconds);
        if (data.length == 0 || new String(data, StandardCharsets.US_ASCII).stripLeading().startsWith("<")) {
            throw new IOException("O SwOS não retornou um arquivo de backup.");
        }
        return data;
    }

    private static long ipv4Value(JsonNode field) {
        long value = field.asLong();
        return field.isIntegralNumber() && value > 0 && value <= 0xffffffffL ? value : 0;
    }

    private JsonNode readObject(String address, Connection credentials, String path) throws IOException {
        return parseObject(new String(get(address, credentials, path, READ_TIMEOUT), StandardCharsets.UTF_8));
    }

    static JsonNode parseObject(String body) throws IOException {
        String json = SWOS_VALUE.matcher(body).replaceAll(match -> match.group(1) == null
            ? Matcher.quoteReplacement(match.group())
            : new BigInteger(match.group(1), 16).toString());
        var parsed = MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .readTree(json);
        if (parsed == null || !parsed.isObject()) throw new IOException("Resposta inválida do SwOS.");
        return parsed;
    }

    private byte[] get(String address, Connection credentials, String path, int timeoutSeconds) throws IOException {
        URI uri;
        try {
            uri = new URI("http", null, address, credentials.port(), path, null, null);
            if (uri.getHost() == null || !address.equals(uri.getHost())) throw new URISyntaxException(address, "Host inválido");
        } catch (URISyntaxException ex) {
            throw new IOException("Endereço de gerência inválido para o SwOS.", ex);
        }

        var authentication = new BasicCredentialsProvider();
        authentication.setCredentials(new AuthScope(uri.getHost(), credentials.port()),
            new UsernamePasswordCredentials(credentials.login(), credentials.password().toCharArray()));
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
            .setDefaultConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(READ_TIMEOUT))
                .setSocketTimeout(Timeout.ofSeconds(timeoutSeconds)).build()).build();
        try (var client = HttpClients.custom().setConnectionManager(manager)
                .setDefaultCredentialsProvider(authentication)
                .setDefaultRequestConfig(RequestConfig.custom()
                    .setResponseTimeout(Timeout.ofSeconds(timeoutSeconds)).build())
                .disableRedirectHandling().disableAutomaticRetries().build()) {
            var request = new HttpGet(uri);
            request.setVersion(HttpVersion.HTTP_1_0);
            return client.execute(request, response -> {
                if (response.getCode() == 401 || response.getCode() == 403) throw new AuthenticationRejected();
                if (response.getCode() != 200 || response.getEntity() == null) {
                    throw new IOException("Resposta HTTP " + response.getCode() + " ao consultar o SwOS.");
                }
                try (var body = response.getEntity().getContent()) {
                    byte[] data = body.readNBytes(MAX_RESPONSE + 1);
                    if (data.length > MAX_RESPONSE) throw new IOException("Resposta do SwOS excedeu o tamanho permitido.");
                    return data;
                }
            });
        }
    }
}
