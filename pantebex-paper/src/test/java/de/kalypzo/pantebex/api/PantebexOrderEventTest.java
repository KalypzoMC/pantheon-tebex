package de.kalypzo.pantebex.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonObject;
import de.kalypzo.pantheon.player.LocalPanPlayer;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

class PantebexOrderEventTest {
    ServerMock server;
    Plugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    static PantebexOrderEvent event() {
        LocalPanPlayer player = (LocalPanPlayer) Proxy.newProxyInstance(
                PantebexOrderEventTest.class.getClassLoader(), new Class<?>[] {LocalPanPlayer.class}, (p, m, a) -> null);
        return new PantebexOrderEvent(
                player, "tx-1", List.of(new OrderProduct(1, "Rank", 1, Map.of())), new JsonObject());
    }

    void fire(PantebexOrderEvent e) {
        CompletableFuture.runAsync(() -> Bukkit.getPluginManager().callEvent(e)).join();
    }

    class Canceller implements Listener {
        @EventHandler(priority = EventPriority.LOW)
        void on(PantebexOrderEvent e) {
            e.setCancelled(true);
        }
    }

    class Fulfiller implements Listener {
        @EventHandler(priority = EventPriority.HIGH)
        void on(PantebexOrderEvent e) {
            e.fulfilment(plugin, 1, "x");
        }
    }

    class EarlyFulfiller implements Listener {
        @EventHandler(priority = EventPriority.LOW)
        void on(PantebexOrderEvent e) {
            e.fulfilment(plugin, 1, "x");
        }
    }

    class LateCanceller implements Listener {
        @EventHandler(priority = EventPriority.HIGH)
        void on(PantebexOrderEvent e) {
            e.setCancelled(true);
        }
    }

    @Test
    void fulfilmentAfterCancelWins() {
        server.getPluginManager().registerEvents(new Canceller(), plugin);
        server.getPluginManager().registerEvents(new Fulfiller(), plugin);
        var e = event();
        fire(e);
        assertThat(e.isCancelled()).isTrue();
        assertThat(e.effectivelyCancelled()).isFalse();
    }

    @Test
    void fulfilmentBeforeCancelWins() {
        server.getPluginManager().registerEvents(new EarlyFulfiller(), plugin);
        server.getPluginManager().registerEvents(new LateCanceller(), plugin);
        var e = event();
        fire(e);
        assertThat(e.effectivelyCancelled()).isFalse();
        assertThat(e.fulfilments()).hasSize(1);
    }

    @Test
    void cancelledByNamesListenerClass() {
        server.getPluginManager().registerEvents(new Canceller(), plugin);
        var e = event();
        fire(e);
        assertThat(e.effectivelyCancelled()).isTrue();
        assertThat(e.cancelledBy()).isEqualTo(Canceller.class.getName());
    }

    @Test
    void commentBecomesCtx() {
        var e = event();
        e.fulfilment(plugin, 1, "Rang gesetzt");
        assertThat(e.fulfilments().get(0).ctx()).isEqualTo(Map.of("comment", "Rang gesetzt"));
        assertThat(e.fulfilments().get(0).plugin()).isEqualTo(plugin.getName());
    }

    @Test
    void fulfilmentForUnknownProductThrows() {
        assertThatThrownBy(() -> event().fulfilment(plugin, 99, "x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void firingOnMainThreadThrows() {
        var e = event();
        assertThatThrownBy(() -> Bukkit.getPluginManager().callEvent(e)).isInstanceOf(IllegalStateException.class);
    }
}
