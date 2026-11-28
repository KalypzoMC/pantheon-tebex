package de.kalypzo.pantebex.paper;

import com.google.gson.JsonObject;
import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.api.PantebexOrderEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Fires the {@link PantebexOrderEvent} (spec section 7 step 4); production logs ignored cancels. */
public interface OrderOffer {
    /** Empty if the player is no longer on this server (no LocalPanPlayer): no event fired. */
    Optional<Outcome> offer(UUID player, String tx, List<OrderProduct> products, JsonObject raw);

    /** Names of the plugins listening to {@link PantebexOrderEvent}, for the third-offer warning. */
    List<String> listenerPlugins();

    record Outcome(boolean cancelled, @Nullable String cancelledBy, List<PantebexOrderEvent.Fulfilment> fulfilments,
            boolean skipCommon, boolean skipProduct) {}
}
