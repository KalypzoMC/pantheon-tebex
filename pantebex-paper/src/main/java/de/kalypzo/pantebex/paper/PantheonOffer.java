package de.kalypzo.pantebex.paper;

import com.google.gson.JsonObject;
import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.api.PantebexOrderEvent;
import de.kalypzo.pantheon.Pantheon;
import de.kalypzo.pantheon.player.ExpectedOnlinePlayerException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredListener;
import org.slf4j.Logger;

/** Production {@link OrderOffer}: fires the event for an online player. */
public final class PantheonOffer implements OrderOffer {
    private final Pantheon pantheon;
    private final Logger log;

    public PantheonOffer(Pantheon pantheon, Logger log) {
        this.pantheon = pantheon;
        this.log = log;
    }

    @Override
    public Optional<Outcome> offer(UUID uuid, String tx, List<OrderProduct> products, JsonObject raw) {
        var player = Bukkit.getPlayer(uuid);
        if (player == null) return Optional.empty();
        PantebexOrderEvent event;
        try {
            event = new PantebexOrderEvent(pantheon.getPlayer(player), tx, products, raw);
        } catch (ExpectedOnlinePlayerException e) {
            return Optional.empty();
        }
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled() && !event.effectivelyCancelled()) {
            log.warn("{}: cancel by {} ignored, a plugin delivered a product", tx, event.cancelledBy());
        }
        return Optional.of(new Outcome(event.effectivelyCancelled(), event.cancelledBy(), event.fulfilments(),
                event.skipCommon(), event.skipProduct()));
    }

    @Override
    public List<String> listenerPlugins() {
        return Arrays.stream(PantebexOrderEvent.getHandlerList().getRegisteredListeners())
                .map(RegisteredListener::getPlugin).map(p -> p.getName()).distinct().toList();
    }
}
