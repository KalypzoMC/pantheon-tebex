package de.kalypzo.pantebex.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.kalypzo.pantebex.paper.DeliverConfig.Action;
import de.kalypzo.pantebex.paper.DeliverConfig.Executor;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class DeliverConfigTest {
    static DeliverConfig parse(String yaml) throws InvalidConfigException {
        return DeliverConfig.parse(new StringReader(yaml));
    }

    @Test
    void parsesSpecExample() throws Exception {
        var cfg = parse("""
                default-actions:
                  - {type: chat, message: "<success>Danke für deinen Kauf von <highlight>{product_name}</highlight>!"}

                products:
                  - product_id: 6012345
                    skip-default-action: false
                    actions:
                      - {type: title, title: "<h1>VIP", subtitle: "<p>gilt ab sofort", in: 10, stay: 60, out: 10}
                      - {type: delay, duration: 40}
                      - {type: command, command: "lp user {uuid} parent add vip", executor: console}
                      - {type: command, command: "spawn", executor: self}
                """);
        assertThat(cfg.defaultActions()).hasSize(1);
        assertThat(cfg.defaultActions().get(0)).isInstanceOf(Action.Chat.class);
        var entry = cfg.products().get(6012345L);
        assertThat(entry.productId()).isEqualTo(6012345L);
        assertThat(entry.skipDefaultAction()).isFalse();
        assertThat(entry.actions()).isEqualTo(List.of(
                new Action.Title("<h1>VIP", "<p>gilt ab sofort", 10, 60, 10),
                new Action.Delay(40),
                new Action.Command("lp user {uuid} parent add vip", Executor.CONSOLE),
                new Action.Command("spawn", Executor.SELF)));
    }

    @Test
    void unknownTypeFailsWithLine() {
        assertThatThrownBy(() -> parse("""
                products:
                  - product_id: 1
                    actions:
                      - {type: chat, message: "x"}
                      - {type: sound}
                """)).isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 5:");
    }

    @Test
    void missingFieldFailsWithLine() {
        assertThatThrownBy(() -> parse("""
                default-actions:
                  - {type: command, command: "spawn"}
                """)).isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 2:");
    }

    @Test
    void duplicateProductIdFailsWithLine() {
        assertThatThrownBy(() -> parse("""
                products:
                  - product_id: 1
                    actions: []
                  - product_id: 1
                    actions: []
                """)).isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 4:");
    }

    @Test
    void negativeDelayFails() {
        assertThatThrownBy(() -> parse("""
                default-actions:
                  - {type: delay, duration: -1}
                """)).isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 2:");
    }

    @Test
    void unknownKeyAndSyntaxErrorFailWithLine() {
        assertThatThrownBy(() -> parse("default-actions:\n  - {type: delay, duration: 1, foo: 2}\n"))
                .isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 2:");
        assertThatThrownBy(() -> parse("a: [\n"))
                .isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line ");
    }

    @Test
    void emptyFileIsEmptyConfig() throws Exception {
        for (var s : new String[] {"", "# nothing\n", "products: []\n"}) {
            var cfg = parse(s);
            assertThat(cfg.defaultActions()).isEmpty();
            assertThat(cfg.products()).isEmpty();
        }
    }

    @Test
    void intOverflowFailsWithLine() {
        assertThatThrownBy(() -> parse("default-actions:\n  - {type: delay, duration: 4294967296}\n"))
                .isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 2:");
        assertThatThrownBy(() -> parse(
                "default-actions:\n  - {type: title, title: t, in: 3000000000, stay: 1, out: 1}\n"))
                .isInstanceOf(InvalidConfigException.class).hasMessageStartingWith("line 2:");
    }

    @Test
    void controlCharacterFailsAsInvalidConfig() {
        assertThatThrownBy(() -> parse("products: []\u0001\n")).isInstanceOf(InvalidConfigException.class);
    }

    @Test
    void bundledDeliverYmlParses() throws Exception {
        try (var in = getClass().getResourceAsStream("/deliver.yml")) {
            var cfg = DeliverConfig.parse(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            assertThat(cfg.defaultActions()).hasSize(1);
            assertThat(cfg.products()).isEmpty();
        }
    }
}
