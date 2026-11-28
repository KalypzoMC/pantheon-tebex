package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ServiceConfigTest {
    private static Map<String, String> required() {
        Map<String, String> env = new HashMap<>();
        env.put("PANTHEON_AGORA_ADDRESS", "localhost:9090");
        env.put("PANTHEON_NODE_ID", "pantebex");
        env.put("PANTHEON_AGORA_TOKEN", "agora-token-xyz");
        env.put("TEBEX_WEBHOOK_SECRET", "super-secret-value");
        return env;
    }

    @Test
    void fromEnvUsesDefaults() throws Exception {
        ServiceConfig c = ServiceConfig.fromEnv(required());
        assertThat(c.port()).isEqualTo(8080);
        assertThat(c.ipAllowlist()).isEqualTo(Set.of("18.209.80.3", "54.87.231.232"));
        assertThat(c.ipHeader()).isEqualTo("CF-Connecting-IP");
        assertThat(c.dataDir()).isEqualTo(Path.of("/data"));
    }

    @Test
    void blankDataDirMeansDefault() throws Exception {
        Map<String, String> env = required();
        env.put("PANTEBEX_DATA_DIR", "  ");
        assertThat(ServiceConfig.fromEnv(env).dataDir()).isEqualTo(Path.of("/data"));
    }

    @Test
    void emptyAllowlistAndHeaderTurnChecksOff() throws Exception {
        Map<String, String> env = required();
        env.put("PANTEBEX_IP_ALLOWLIST", "");
        env.put("PANTEBEX_IP_HEADER", "");
        ServiceConfig c = ServiceConfig.fromEnv(env);
        assertThat(c.ipAllowlist()).isEmpty();
        assertThat(c.ipHeader()).isNull();
    }

    @Test
    void allowlistIsTrimmed() throws Exception {
        Map<String, String> env = required();
        env.put("PANTEBEX_IP_ALLOWLIST", " 1.1.1.1 , ,2.2.2.2");
        assertThat(ServiceConfig.fromEnv(env).ipAllowlist()).isEqualTo(Set.of("1.1.1.1", "2.2.2.2"));
    }

    @Test
    void missingSecretFails() {
        Map<String, String> env = required();
        env.remove("TEBEX_WEBHOOK_SECRET");
        assertThatThrownBy(() -> ServiceConfig.fromEnv(env))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("TEBEX_WEBHOOK_SECRET");
    }

    @Test
    void missingAgoraVariableFailsWithName() {
        Map<String, String> env = required();
        env.remove("PANTHEON_NODE_ID");
        assertThatThrownBy(() -> ServiceConfig.fromEnv(env))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("PANTHEON_NODE_ID");
    }

    @Test
    void invalidPortFailsWithoutValue() {
        Map<String, String> env = required();
        env.put("PANTEBEX_PORT", "abc");
        assertThatThrownBy(() -> ServiceConfig.fromEnv(env))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("PANTEBEX_PORT")
                .hasMessageNotContaining("abc");
    }

    @Test
    void toStringHidesSecret() throws Exception {
        String s = ServiceConfig.fromEnv(required()).toString();
        assertThat(s).doesNotContain("super-secret-value").doesNotContain("agora-token-xyz");
    }
}
