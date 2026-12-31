package example;

import java.util.Map;
import java.util.Optional;
import lab.modelcore.api.BoneOverride;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.api.ModelDisplay;
import lab.modelcore.api.NativeDisplay;
import lab.modelcore.api.PackState;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Paper 主线程示例。把此类和 ModelCoreProbe 放进调用方，依赖 ModelCore，勿打包 API。
 * 显式调用 start 才会创建展示和调试粒子。展示对合格观察者可见，粒子仅发给本人。
 * 保存返回的 Session，退出演示或停用插件时调用 close。此示例使用 Paper 同步调度器。
 */
public final class RuntimePilot {
    private RuntimePilot() {}

    public interface Session extends AutoCloseable {
        void pose();
        void restorePose();
        /** 传 0、1、2 固定整个实例的精度，传 -1 恢复按距离选择。共享实体或缺少分层时返回 false。 */
        boolean geometryLevel(int level);
        @Override void close();
    }

    /** 旧版服务、资源包未就绪或示例未导入时不创建展示。配额和调度错误交给调用方处理。 */
    public static Optional<Session> start(Plugin owner, Player viewer) {
        requireMain();
        var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
        if (!ModelCoreProbe.supports(api, 1, "MODEL_DISPLAY", "ENTITY_ATTACHMENT", "NATIVE_BONE_CONTROL"))
            return Optional.empty();
        return Adapter.open(api, owner, viewer);
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Call RuntimePilot on the Paper main thread");
    }

    // 仅在协商成功后载入引用新版骨骼接口的类。
    private static final class Adapter implements Session {
        private final NativeDisplay display;
        private final int levels;
        private BukkitTask marker;

        private Adapter(NativeDisplay display, int levels) {
            this.display = display;
            this.levels = levels;
        }

        static Optional<Session> open(ModelCoreService api, Plugin owner, Player viewer) {
            if (!viewer.isOnline() || api.packState(viewer) != PackState.LOADED) return Optional.empty();
            var model = api.modelForBackend("pilot", "native").orElse(null);
            if (model == null || model.animationIndex("idle") < 0) return Optional.empty();
            var sampler = api.nativeSampler(model.id()).orElse(null);
            if (sampler == null) return Optional.empty();
            var nodes = sampler.boneNodes();
            if (nodes.stream().noneMatch(n -> n.writable() && n.key().equals("bone:head")) ||
                nodes.stream().noneMatch(n -> n.writable() && n.key().equals("bone:arm")) ||
                nodes.stream().noneMatch(n -> n.locator() && n.key().equals("locator:hand_tip")))
                return Optional.empty();

            var handle = api.attach(owner, viewer, model.id(), ModelDisplay.Renderer.NATIVE,
                DisplayAnimation.looping(model.animationIndex("idle")), 1f, new EntityAttachment(1.5, 0, 0, false, 1));
            try {
                if (!(handle instanceof NativeDisplay group)) {
                    handle.close();
                    return Optional.empty();
                }
                int levels = group.virtual() && api.features().contains(ModelCoreService.Feature.GEOMETRY_LOD)
                    ? group.geometry(viewer).levels() : 1;
                var session = new Adapter(group, levels);
                group.onRetire(reason -> session.stopMarker());
                session.pose();
                var world = viewer.getWorld();
                session.marker = owner.getServer().getScheduler().runTaskTimer(owner, () -> {
                    if (!group.isAlive() || !viewer.isOnline() || world != viewer.getWorld() ||
                            api.packState(viewer) != PackState.LOADED) {
                        session.close();
                        return;
                    }
                    // 世界坐标已包含宿主变换。采样的是逻辑时刻，客户端可能仍在插值。
                    var tip = group.bonePose("locator:hand_tip");
                    viewer.spawnParticle(Particle.END_ROD, tip.x(), tip.y(), tip.z(), 1, 0, 0, 0, 0);
                }, 1L, 2L);
                return Optional.of(session);
            } catch (RuntimeException | Error failure) {
                try { handle.close(); }
                catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        @Override public void pose() {
            requireMain();
            // 右手系 xyzw。头部绕 Y 转 30°，手臂绕 Z 抬高 90°，一次提交两个增量。
            double half = Math.toRadians(15);
            display.setBoneOverrides(Map.of(
                "bone:head", BoneOverride.rotate(0, Math.sin(half), 0, Math.cos(half)),
                "bone:arm", BoneOverride.rotate(0, 0, 1, 1)));
        }

        @Override public void restorePose() {
            requireMain();
            display.clearBoneOverrides();
        }

        @Override public boolean geometryLevel(int level) {
            requireMain();
            if (levels == 1) return false;
            display.geometryLevel(level);
            return true;
        }

        private void stopMarker() {
            if (marker != null) marker.cancel();
            marker = null;
        }

        @Override public void close() {
            requireMain();
            stopMarker();
            if (display.isAlive()) display.close();
        }
    }
}
