package de.kalypzo.pantebex.service;

import de.kalypzo.pantheon.agora.NodeConfig;
import de.kalypzo.pantheon.agora.NodeConfigException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Service settings read from environment variables. */
public record ServiceConfig(
        NodeConfig agora,
        byte[] webhookSecret,
        int port,
        Set<String> ipAllowlist,
        @Nullable String ipHeader,
        Path dataDir) {

    static final String ENV_SECRET = "TEBEX_WEBHOOK_SECRET";
    static final String ENV_PORT = "PANTEBEX_PORT";
    static final String ENV_ALLOWLIST = "PANTEBEX_IP_ALLOWLIST";
    static final String ENV_IP_HEADER = "PANTEBEX_IP_HEADER";
    static final String ENV_DATA_DIR = "PANTEBEX_DATA_DIR";

    public static ServiceConfig fromEnv(Map<String, String> env) throws ConfigException {
        NodeConfig agora;
        try {
            agora = NodeConfig.fromEnv(env);
        } catch (NodeConfigException e) {
            throw new ConfigException(e.getMessage(), e);
        }
        String secret = env.get(ENV_SECRET);
        if (secret == null || secret.isBlank()) {
            throw new ConfigException("Missing environment variable " + ENV_SECRET);
        }
        int port;
        try {
            port = Integer.parseInt(env.getOrDefault(ENV_PORT, "8080").trim());
        } catch (NumberFormatException e) {
            throw new ConfigException(ENV_PORT + " must be an integer");
        }
        if (port < 1 || port > 65535) {
            throw new ConfigException(ENV_PORT + " must be between 1 and 65535");
        }
        Set<String> allowlist = Arrays.stream(env.getOrDefault(ENV_ALLOWLIST, "18.209.80.3,54.87.231.232").split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        String header = env.getOrDefault(ENV_IP_HEADER, "CF-Connecting-IP").trim();
        String dataDir = env.getOrDefault(ENV_DATA_DIR, "").trim();
        return new ServiceConfig(
                agora,
                secret.getBytes(StandardCharsets.UTF_8),
                port,
                allowlist,
                header.isEmpty() ? null : header,
                Path.of(dataDir.isEmpty() ? "/data" : dataDir));
    }

    @Override
    public String toString() {
        return "ServiceConfig[agora=" + agora + ", port=" + port + ", ipAllowlist=" + ipAllowlist
                + ", ipHeader=" + ipHeader + ", dataDir=" + dataDir + "]";
    }
}
