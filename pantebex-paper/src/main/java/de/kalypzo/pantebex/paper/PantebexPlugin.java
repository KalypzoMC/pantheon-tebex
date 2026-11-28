package de.kalypzo.pantebex.paper;

import static de.kalypzo.pantebex.paper.PantebexFields.PENDING_ORDERS;

import de.kalypzo.pantheon.Pantheon;
import de.kalypzo.pantheon.data.Subscription;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class PantebexPlugin extends JavaPlugin implements Listener {
    private ExecutorService executor;
    private Subscription subscription;
    private Pantheon pantheon;
    private Delivery delivery;

    @Override
    public void onEnable() {
        var log = getSLF4JLogger();
        var file = getDataFolder().toPath().resolve("deliver.yml");
        DeliverConfig config;
        try {
            if (Files.notExists(file)) saveResource("deliver.yml", false);
            try (var reader = Files.newBufferedReader(file)) {
                config = DeliverConfig.parse(reader);
            }
        } catch (InvalidConfigException e) {
            log.error("deliver.yml is invalid: {}", e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        } catch (IOException e) {
            log.error("deliver.yml could not be read", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        pantheon = Pantheon.get(this);
        var store = new PantheonOrderStore(pantheon);
        try {
            store.declareIndexes();
        } catch (RuntimeException e) {
            log.warn("indexes of pantebex:delivery_attempts could not be declared", e);
        }
        executor = Executors.newVirtualThreadPerTaskExecutor();
        var node = System.getenv("PANTHEON_NODE_ID");
        var fixed = config;
        delivery = new Delivery(store, new PantheonOffer(pantheon, log),
                new ActionRunner(this, pantheon.theme(), log, config.defaultActions()), () -> fixed, executor,
                node == null ? "unknown" : node, Clock.systemUTC(), log);
        subscription = pantheon.players().onChange(PENDING_ORDERS, (pl, before, after) -> delivery.check(pl.uniqueId(), after));
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        var p = e.getPlayer();
        delivery.check(p.getUniqueId(), pantheon.getPlayer(p).data().get(PENDING_ORDERS));
    }

    @Override
    public void onDisable() {
        if (subscription != null) subscription.unsubscribe();
        if (executor == null) return;
        executor.shutdown();
        try {
            // pending attempt writes hop back onto this executor
            executor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
