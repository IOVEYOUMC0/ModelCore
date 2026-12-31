package lab.modelcore;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import lab.modelcore.api.*;
import lab.modelcore.api.PreviewResult.Reason;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Isolated pages have no browser targets. Every update retires all three previous action keys. */
final class StandalonePreviews {
    record Page(Catalog.Model model, PreviewOptions options, String prefix) {
        Page(Catalog.Model model, PreviewOptions options) {
            this(model, options.select(model.id(), options.animation()), "preview/" + UUID.randomUUID() + "/");
        }
        Reason action(String key) {
            if (!key.startsWith(prefix)) return null;
            return switch (key.substring(prefix.length())) {
                case "confirm" -> Reason.CONFIRMED;
                case "cancel" -> Reason.CANCELLED;
                case "back" -> Reason.BACK;
                default -> null;
            };
        }
    }

    private final Plugin plugin;
    private final Catalog catalog;
    private final PackPublisher packs;
    private final BiConsumer<Player, Page> show;
    private final Map<UUID, Session> open = new ConcurrentHashMap<>();
    private final Set<UUID> disconnecting = ConcurrentHashMap.newKeySet();
    private volatile boolean retired;

    StandalonePreviews(Plugin plugin, Catalog catalog, PackPublisher packs, BiConsumer<Player, Page> show) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.packs = packs;
        this.show = show;
    }

    static boolean ready(Player player, PackPublisher packs) {
        return player.isOnline() && player.hasPermission(ModelCorePermissions.PREVIEW) && packs.ready(player);
    }

    Optional<PreviewSession> open(Plugin owner, Player player, PreviewOptions options,
                                  ModelAccessProvider access, Consumer<PreviewResult> result) {
        if (retired || !owner.isEnabled() || disconnecting.contains(player.getUniqueId())
                || !ready(player, packs)) return Optional.empty();
        var session = new Session(owner, player, Objects.requireNonNull(access), Objects.requireNonNull(result));
        if (open.putIfAbsent(session.id, session) != null) return Optional.empty();
        try {
            return session.draw(options) ? Optional.of(session) : Optional.empty();
        } finally {
            if (session.page == null) open.remove(session.id, session);
        }
    }

    private Session find(Player player) {
        Session session = open.get(player.getUniqueId());
        return session != null && session.player == player ? session : null;
    }

    /** A rejected click can arrive off the player's thread. Release its session without touching Bukkit UI. */
    void rejected(Player player, String key) {
        Session session = find(player);
        Page page = session == null ? null : session.page;
        if (page != null && page.action(key) != null) open.remove(session.id, session);
    }

    void click(Player player, String key) {
        Session session = find(player);
        if (session == null || !session.isOpen()) return;
        Page page = session.page;
        Reason reason = page.action(key);
        if (reason == null) return;
        if (!packs.ready(player)) reason = Reason.PACK_UNAVAILABLE;
        else if (reason == Reason.CONFIRMED) {
            try {
                if (!session.access.allowed(player, page.model().id()) || !ready(player, packs))
                    reason = Reason.ACCESS_DENIED;
            } catch (RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Preview permission check failed: " + error);
                reason = Reason.ACCESS_DENIED;
            }
        }
        // A policy can trigger another operation before returning.
        if (session.page == page && session.isOpen()) session.finish(reason, false);
    }

    boolean end(Player player, Reason reason) {
        Session session = find(player);
        if (session == null) return true;
        // PlayerQuitEvent can still report isOnline(). A callback opening a new session
        // would retain the departing player and block the next connection with that UUID.
        if (reason == Reason.DISCONNECTED) disconnecting.add(session.id);
        try { session.finish(reason, reason == Reason.CLOSED); }
        finally { if (reason == Reason.DISCONNECTED) disconnecting.remove(session.id); }
        // The callback may synchronously open a different preview. Never overwrite its page.
        return find(player) == null;
    }

    void disable(Plugin owner) {
        for (Session session : open.values()) if (session.owner == owner) open.remove(session.id, session);
    }

    void withdraw() {
        for(var session:java.util.List.copyOf(open.values())) session.finish(Reason.RELOADED,true);
    }
    void withdraw(Set<String> ids) {
        for(var session:List.copyOf(open.values())) if(session.page!=null && ids.contains(session.page.model.id()))
            session.finish(Reason.RELOADED,true);
    }

    void retire() {
        retired = true;
        for (Session session : open.values()) {
            if (open.remove(session.id, session) && session.page != null && plugin.isEnabled())
                RuntimeThreads.later(plugin, session.player, () -> session.notifyOwner(Reason.RELOADED));
        }
    }

    private final class Session implements PreviewSession {
        final Plugin owner;
        final Player player;
        final UUID id;
        final ModelAccessProvider access;
        final Consumer<PreviewResult> callback;
        volatile Page page;

        Session(Plugin owner, Player player, ModelAccessProvider access, Consumer<PreviewResult> callback) {
            this.owner = owner;
            this.player = player;
            this.id = player.getUniqueId();
            this.access = access;
            this.callback = callback;
        }

        private boolean current() { return !retired && owner.isEnabled() && open.get(id) == this; }
        @Override public boolean isOpen() { return page != null && current(); }
        @Override public PreviewOptions options() { return page.options(); }

        @Override public boolean update(PreviewOptions options) {
            ExternalDisplays.requireMain();
            RuntimeThreads.requireEntity(player);
            return isOpen() && draw(options);
        }

        boolean draw(PreviewOptions options) {
            int index = catalog.find(options.modelId());
            if (index < 0 || !current() || !ready(player, packs)) return false;
            Catalog.Model model = catalog.get(index);
            Page before = page;
            if (!access.allowed(player, model.id()) || page != before || !current() || !ready(player, packs)) return false;
            ApiBridge.animation(model, options.animation());
            var next = new Page(model, options);
            show.accept(player, next);
            if (!current() || page != before) return false;
            page = next;
            return true;
        }

        @Override public void close() {
            ExternalDisplays.requireMain();
            RuntimeThreads.requireEntity(player);
            if (isOpen()) finish(Reason.CLOSED, true);
        }

        void finish(Reason reason, boolean dismiss) {
            if (!open.remove(id, this) || page == null) return;
            try {
                // Button clicks close on the client. Never clear a newer screen from a delayed callback.
                if (dismiss && player.isOnline()) player.closeDialog();
            } finally {
                notifyOwner(reason);
            }
        }

        void notifyOwner(Reason reason) {
            if (!owner.isEnabled()) return;
            try { callback.accept(new PreviewResult(options(), reason)); }
            catch (RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Preview callback for " + owner.getName() + " failed: " + error);
            }
        }
    }
}
