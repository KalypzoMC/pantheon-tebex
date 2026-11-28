package de.kalypzo.pantebex.paper;

import static org.assertj.core.api.Assertions.assertThat;

import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.paper.ActionPort.Planned;
import de.kalypzo.pantebex.paper.DeliverConfig.Action;
import de.kalypzo.pantheon.language.Theme;
import de.kalypzo.pantheon.language.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.slf4j.LoggerFactory;

class ActionRunnerTest {
    static final TextColor HIGHLIGHT = TextColor.color(0x112233);

    ServerMock server;
    PlayerMock player;
    ActionRunner runner;
    org.bukkit.plugin.Plugin plugin;
    Theme theme;
    final List<Action> defaults = new ArrayList<>();
    /** Console commands and self commands in execution order, e.g. "console:probe x", "self:probe y". */
    final List<String> events = new ArrayList<>();
    final List<String> done = new ArrayList<>();
    final List<Map<String, String>> ctxs = new ArrayList<>();

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
        player = server.addPlayer("Steve");
        server.getCommandMap().register("test", new Command("probe") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                events.add((sender == server.getConsoleSender() ? "console:" : "self:") + String.join(" ", args));
                return true;
            }
        });
        theme = new Theme() {
            @Override
            public Style style(ThemeStyle s) {
                return Style.style(s == ThemeStyle.HIGHLIGHT ? HIGHLIGHT : NamedTextColor.WHITE);
            }

            @Override
            public TextColor color(ThemeStyle s) {
                return style(s).color();
            }
        };
        runner = new ActionRunner(plugin, theme, LoggerFactory.getLogger(ActionRunnerTest.class), defaults);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    static OrderProduct product(long id, String name) {
        return new OrderProduct(id, name, 3, Map.of());
    }

    void run(Planned... planned) {
        runner.run(player.getUniqueId(), "tbx-1", List.of(planned), (id, ctx) -> {
            done.add(String.valueOf(id));
            ctxs.add(ctx);
        });
    }

    /** Drains the player's chat into {@code events} as "chat:..." and returns the last drained text. */
    String chat() {
        String last = null;
        Component c;
        while ((c = player.nextComponentMessage()) != null) {
            last = PlainTextComponentSerializer.plainText().serialize(c);
            events.add("chat:" + last);
        }
        return last;
    }

    /** One tick at a time, draining chat after each, so chat and commands land in {@code events} in order. */
    void ticks(int n) {
        for (int i = 0; i < n; i++) {
            server.getScheduler().performTicks(1);
            chat();
        }
    }

    static Action.Command console(String c) {
        return new Action.Command(c, DeliverConfig.Executor.CONSOLE);
    }

    static Action.Command self(String c) {
        return new Action.Command(c, DeliverConfig.Executor.SELF);
    }

    @Test
    void runsDefaultsThenProductActionsInOrder() {
        defaults.add(new Action.Chat("hi {product_name}"));
        run(new Planned(product(7, "Vip"), true, List.of(console("probe {uuid} {product_id} {quantity} {transaction_id}"))));
        ticks(5);
        assertThat(events).containsExactly("chat:hi Vip", "console:" + player.getUniqueId() + " 7 3 tbx-1");
        assertThat(done).containsExactly("7");
    }

    @Test
    void delayWaitsTicks() {
        run(new Planned(product(7, "Vip"), false, List.of(new Action.Delay(40), new Action.Chat("later"))));
        server.getScheduler().performTicks(39);
        assertThat(chat()).isNull();
        server.getScheduler().performTicks(3);
        assertThat(chat()).isEqualTo("later");
        assertThat(done).containsExactly("7");
    }

    @Test
    void playerLeavesDuringDelay() {
        run(new Planned(product(7, "Vip"), false, List.of(new Action.Delay(40), new Action.Chat("x"),
                self("probe self"), console("probe console"))));
        server.getScheduler().performTicks(10);
        player.disconnect();
        server.getScheduler().performTicks(40);
        assertThat(events).containsExactly("console:console");
        assertThat(done).containsExactly("7");
        assertThat(ctxs.get(0)).containsEntry("skippedOffline", "2");
    }

    @Test
    void themeTagsResolve() {
        run(new Planned(product(7, "Vip"), false, List.of(new Action.Chat("<highlight>x</highlight>"))));
        server.getScheduler().performTicks(5);
        Component c = player.nextComponentMessage();
        assertThat(c.children().isEmpty() ? c.color() : c.children().get(0).color()).isEqualTo(HIGHLIGHT);
    }

    @Test
    void placeholderValuesAreEscapedInChat() {
        run(new Planned(product(7, "<red>x"), false, List.of(new Action.Chat("buy {product_name}"))));
        server.getScheduler().performTicks(5);
        assertThat(chat()).isEqualTo("buy <red>x");
    }

    @Test
    void productsRunOneAfterAnother() {
        run(new Planned(product(1, "A"), false, List.of(new Action.Delay(10), console("probe a"))),
                new Planned(product(2, "B"), false, List.of(console("probe b"))));
        server.getScheduler().performTicks(30);
        assertThat(events).containsExactly("console:a", "console:b");
        assertThat(done).containsExactly("1", "2");
    }

    @Test
    void consoleAndPlayerStepsKeepOrder() {
        run(new Planned(product(1, "A"), false,
                List.of(new Action.Chat("one"), console("probe mid"), new Action.Chat("two"))));
        ticks(10);
        assertThat(events).containsExactly("chat:one", "console:mid", "chat:two");
    }

    @Test
    void selfCommandAndTitleRun() {
        // MockBukkit does not record Adventure titles (nextTitle only sees legacy sendTitle), so the title is
        // proven by: no error logged (an exception in showTitle is logged by the runner) and the chain goes on.
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start();
        var log = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("title-test");
        log.addAppender(logs);
        runner = new ActionRunner(plugin, theme, log, defaults);
        run(new Planned(product(1, "A"), false, List.of(self("/probe me"),
                new Action.Title("<highlight>T</highlight>", "sub {product_name}", 1, 2, 3), console("probe end"))));
        ticks(10);
        assertThat(events).containsExactly("self:me", "console:end");
        assertThat(done).containsExactly("1");
        assertThat(logs.list).isEmpty();
    }

    @Test
    void retiredEntitySchedulerCountsAsSkippedAndChainContinues() {
        runner = new ActionRunner(plugin, theme, LoggerFactory.getLogger("t"), defaults) {
            @Override
            io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtPlayer(
                    org.bukkit.entity.Player p, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> task,
                    Runnable retired) {
                return null;
            }
        };
        run(new Planned(product(1, "A"), false, List.of(new Action.Chat("x"), console("probe after"))));
        ticks(10);
        assertThat(events).containsExactly("console:after");
        assertThat(done).containsExactly("1");
        assertThat(ctxs.get(0)).containsEntry("skippedOffline", "1");
    }
}
