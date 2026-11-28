package de.kalypzo.pantebex.paper;

import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.paper.DeliverConfig.Action;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.util.Ticks;
import de.kalypzo.pantheon.language.Theme;
import de.kalypzo.pantheon.language.ThemeStyle;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;

/**
 * Runs actions one step after the other on the Folia schedulers: console and delays on the global region,
 * everything at the player on its entity scheduler. A step that cannot reach the player counts as skipped.
 */
public class ActionRunner implements ActionPort {
    private final Plugin plugin;
    private final Logger log;
    private final List<Action> defaultActions;
    private final TagResolver themeTags;

    /** {@code defaultActions} run before the own actions of every product whose {@code runDefaults} is set. */
    public ActionRunner(Plugin plugin, Theme theme, Logger log, List<Action> defaultActions) {
        this.plugin = plugin;
        this.log = log;
        this.defaultActions = defaultActions;
        var resolvers = new ArrayList<TagResolver>();
        for (var s : ThemeStyle.values()) {
            resolvers.add(TagResolver.resolver(s.tagName(), Tag.styling(b -> b.merge(theme.style(s)))));
        }
        this.themeTags = TagResolver.resolver(resolvers);
    }

    @Override
    public void run(UUID player, String tx, List<Planned> products, BiConsumer<Long, Map<String, String>> done) {
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> product(player, tx, products, 0, done));
    }

    private void product(UUID player, String tx, List<Planned> products, int index,
            BiConsumer<Long, Map<String, String>> done) {
        if (index >= products.size()) return;
        var planned = products.get(index);
        var actions = new ArrayList<Action>();
        if (planned.runDefaults()) actions.addAll(defaultActions);
        actions.addAll(planned.actions());
        step(new Ctx(player, tx, planned.product()), actions, 0, 0, skipped -> {
            try {
                done.accept(planned.product().id(), skipped == 0 ? Map.of() : Map.of("skippedOffline", String.valueOf(skipped)));
            } catch (RuntimeException e) {
                log.error("{}: done callback for product {} failed", tx, planned.product().id(), e);
            }
            product(player, tx, products, index + 1, done);
        });
    }

    private record Ctx(UUID player, String tx, OrderProduct product) {}

    private void step(Ctx ctx, List<Action> actions, int i, int skipped, java.util.function.IntConsumer end) {
        if (i >= actions.size()) {
            end.accept(skipped);
            return;
        }
        var global = Bukkit.getGlobalRegionScheduler();
        var action = actions.get(i);
        // next runs after the current step, on whatever thread that step ended on
        Runnable next = () -> step(ctx, actions, i + 1, skipped, end);
        Runnable nextSkipped = () -> step(ctx, actions, i + 1, skipped + 1, end);
        switch (action) {
            case Action.Delay d -> schedule(ctx, action, next, () -> global.runDelayed(plugin, t -> next.run(), Math.max(1, d.ticks())));
            case Action.Command c when c.executor() == DeliverConfig.Executor.CONSOLE ->
                schedule(ctx, action, next, () -> global.run(plugin, t -> {
                    guarded(ctx, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), fill(c.command(), ctx, false)));
                    next.run();
                }));
            default -> {
                var online = Bukkit.getPlayer(ctx.player());
                if (online == null) {
                    nextSkipped.run();
                    return;
                }
                // null: the entity scheduler is retired and calls neither task nor retired
                ScheduledTask scheduled;
                try {
                    scheduled = runAtPlayer(online, t -> {
                        guarded(ctx, () -> playerAction(online, action, ctx));
                        next.run();
                    }, nextSkipped);
                } catch (RuntimeException e) {
                    log.error("{}: action {} could not be scheduled", ctx.tx(), action, e);
                    next.run();
                    return;
                }
                if (scheduled == null) nextSkipped.run();
            }
        }
    }

    /** Only the scheduling call is guarded; the continuation runs from the task, never from here after success. */
    private void schedule(Ctx ctx, Action action, Runnable next, Runnable scheduling) {
        try {
            scheduling.run();
        } catch (RuntimeException e) {
            log.error("{}: action {} could not be scheduled", ctx.tx(), action, e);
            next.run();
        }
    }

    /** Seam for tests; null means the entity scheduler is retired. */
    @Nullable
    ScheduledTask runAtPlayer(Player player, Consumer<ScheduledTask> task, Runnable retired) {
        return player.getScheduler().run(plugin, task, retired);
    }

    private void playerAction(Player p, Action action, Ctx ctx) {
        var mm = MiniMessage.miniMessage();
        switch (action) {
            case Action.Chat c -> p.sendMessage(mm.deserialize(fill(c.message(), ctx, true), themeTags));
            case Action.Title t -> p.showTitle(Title.title(
                    mm.deserialize(fill(t.title(), ctx, true), themeTags),
                    mm.deserialize(fill(t.subtitle(), ctx, true), themeTags),
                    Title.Times.times(Ticks.duration(t.in()), Ticks.duration(t.stay()), Ticks.duration(t.out()))));
            case Action.Command c -> {
                var cmd = fill(c.command(), ctx, false);
                p.performCommand(cmd.startsWith("/") ? cmd.substring(1) : cmd);
            }
            case Action.Delay d -> throw new IllegalStateException();
        }
    }

    /** An action that throws is logged and counts as done, so the chain and the done callback survive. */
    private void guarded(Ctx ctx, Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.error("{}: action for product {} failed", ctx.tx(), ctx.product().id(), e);
        }
    }

    private static String fill(String template, Ctx ctx, boolean escape) {
        var online = Bukkit.getPlayer(ctx.player());
        var name = online != null ? online.getName() : Bukkit.getOfflinePlayer(ctx.player()).getName();
        var values = new LinkedHashMap<String, String>();
        values.put("{player}", name == null ? ctx.player().toString() : name);
        values.put("{uuid}", ctx.player().toString());
        values.put("{product_id}", String.valueOf(ctx.product().id()));
        values.put("{product_name}", ctx.product().name());
        values.put("{quantity}", String.valueOf(ctx.product().quantity()));
        values.put("{transaction_id}", ctx.tx());
        var out = template;
        for (var e : values.entrySet()) {
            out = out.replace(e.getKey(), escape ? MiniMessage.miniMessage().escapeTags(e.getValue()) : e.getValue());
        }
        return out;
    }
}
