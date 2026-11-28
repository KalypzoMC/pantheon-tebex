package de.kalypzo.pantebex.api;

import com.google.gson.JsonObject;
import de.kalypzo.pantheon.player.LocalPanPlayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.Nullable;

/** An order for one player on this server. Asynchronous. */
public final class PantebexOrderEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    /** Internal, used by Pantebex. */
    @ApiStatus.Internal
    public record Fulfilment(String plugin, long productId, Map<String, String> ctx) {}

    private final LocalPanPlayer player;
    private final String transactionId;
    private final List<OrderProduct> products;
    private final JsonObject raw;
    private final List<Fulfilment> fulfilments = new ArrayList<>();
    private boolean skipCommon;
    private boolean skipProduct;
    private boolean cancelled;
    private @Nullable String cancelledBy;

    /** Internal, used by Pantebex. */
    @ApiStatus.Internal
    public PantebexOrderEvent(
            LocalPanPlayer player, String transactionId, List<OrderProduct> products, JsonObject raw) {
        super(true);
        this.player = Objects.requireNonNull(player);
        this.transactionId = Objects.requireNonNull(transactionId);
        this.products = List.copyOf(products);
        this.raw = Objects.requireNonNull(raw);
    }

    public LocalPanPlayer player() {
        return player;
    }

    public String transactionId() {
        return transactionId;
    }

    /** Only the products of this recipient that are still open. */
    public List<OrderProduct> products() {
        return products;
    }

    /** The trimmed webhook; a copy, listeners cannot change the shared state. */
    public JsonObject raw() {
        return raw.deepCopy();
    }

    /** A plugin delivered the product itself. Writes a FULFILMENT attempt with ctx. */
    public void fulfilment(Plugin plugin, long productId, Map<String, String> ctx) {
        Objects.requireNonNull(plugin);
        var copy = Map.copyOf(ctx);
        if (products.stream().noneMatch(p -> p.id() == productId)) {
            throw new IllegalArgumentException("Product " + productId + " is not part of this event");
        }
        fulfilments.add(new Fulfilment(plugin.getName(), productId, copy));
    }

    public void fulfilment(Plugin plugin, long productId, String comment) {
        fulfilment(plugin, productId, Map.of("comment", Objects.requireNonNull(comment)));
    }

    /** Skip the default-actions for all products. */
    public void setSkipConfiguredCommonActions(boolean skip) {
        this.skipCommon = skip;
    }

    /** Skip the configured actions of the products. */
    public void setSkipConfiguredProductActions(boolean skip) {
        this.skipProduct = skip;
    }

    /** Internal, used by Pantebex. */
    @ApiStatus.Internal
    public List<Fulfilment> fulfilments() {
        return List.copyOf(fulfilments);
    }

    /** Internal, used by Pantebex. */
    @ApiStatus.Internal
    public boolean skipCommon() {
        return skipCommon;
    }

    /** Internal, used by Pantebex. */
    @ApiStatus.Internal
    public boolean skipProduct() {
        return skipProduct;
    }

    /** Internal, used by Pantebex. Class name of the listener that cancelled last. */
    @ApiStatus.Internal
    public @Nullable String cancelledBy() {
        return cancelledBy;
    }

    /** Internal, used by Pantebex. A cancel is void once anybody called fulfilment. */
    @ApiStatus.Internal
    public boolean effectivelyCancelled() {
        return cancelled && fulfilments.isEmpty();
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    /** The order stays in pending_orders. Without effect once anybody called {@code fulfilment(...)}. */
    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
        this.cancelledBy = cancel
                ? StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                        .walk(s -> s.map(StackWalker.StackFrame::getDeclaringClass)
                                .filter(c -> c != PantebexOrderEvent.class)
                                .findFirst()
                                .map(Class::getName)
                                .orElse(null))
                : null;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
