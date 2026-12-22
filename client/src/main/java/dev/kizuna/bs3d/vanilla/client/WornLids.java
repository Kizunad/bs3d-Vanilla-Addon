package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * 把这一页上「开着」的身上容器告诉服务器，让世界里身上的包盖跟着开合（BS3D 的 bs3d:lid，别人也看得见）。
 * 随身容器栏显示时，栏里每只身上的包都摊开着内景，算全开；手动内景只算正开着的那一只。
 * 每帧报一次想要的集合，只把变了的发出去；页面关掉时一次全部合上。
 */
final class WornLids {
    private final BooleanSupplier ready;
    private final BiConsumer<String, Boolean> send;
    private Set<String> sent = Set.of();

    /** ready、send 在游戏里是 {@code VolumeModule::ready} 和 {@code VolumeModule::lid}。 */
    WornLids(BooleanSupplier ready, BiConsumer<String, Boolean> send) {
        this.ready = ready;
        this.send = send;
    }

    /** 此刻身上的根容器 ID。不在身上的（拿在手里、收在别的包里、地面包）服务器不记，这里也不报。 */
    static Set<String> worn(Iterable<Container> containers) {
        var result = new LinkedHashSet<String>();
        for (Container container : containers) {
            if (container.getWorn()) {
                result.add(container.getId());
            }
        }
        return result;
    }

    void show(Set<String> open) {
        if (open.equals(sent) || !ready.getAsBoolean()) {
            return;
        }
        for (String id : sent) {
            if (!open.contains(id)) {
                send.accept(id, false);
            }
        }
        for (String id : open) {
            if (!sent.contains(id)) {
                send.accept(id, true);
            }
        }
        sent = Set.copyOf(open);
    }

    void closeAll() {
        if (!sent.isEmpty()) {
            send.accept("", false);
        }
        sent = Set.of();
    }
}
