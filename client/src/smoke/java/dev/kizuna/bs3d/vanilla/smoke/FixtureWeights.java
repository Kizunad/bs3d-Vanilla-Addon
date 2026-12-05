package dev.kizuna.bs3d.vanilla.smoke;

import dev.kizuna.backpack3d.client.ContainerDetails;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import net.minecraft.network.chat.Component;

/**
 * 冒烟里顶替重量附属的读数来源：这套运行环境没有装 Weights 和 Burden，随身容器栏的顶行、负重条和每块的重量
 * 由探针按步骤喂数来截图。只验证栏怎么画，不验证重量怎么算。
 */
final class FixtureWeights implements ContainerDetails.Provider {
    /** 和 Burden 默认设置同一套线：35 kg 起偏重，224 kg 起超载；中间 70 kg 那条也画出来。 */
    static final List<ContainerDetails.Tier> TIERS = List.of(
            new ContainerDetails.Tier(0, ContainerDetails.Level.NORMAL),
            new ContainerDetails.Tier(35_000, ContainerDetails.Level.HEAVY),
            new ContainerDetails.Tier(70_000, ContainerDetails.Level.HEAVY),
            new ContainerDetails.Tier(224_000, ContainerDetails.Level.OVERLOADED));

    private final Map<String, Long> containers = new HashMap<>();
    private Optional<ContainerDetails.Load> load = Optional.empty();

    void show(long totalGrams, long effectiveGrams, List<ContainerDetails.Tier> tiers) {
        load = Optional.of(new ContainerDetails.Load(totalGrams, effectiveGrams, tiers));
    }

    void container(String id, long grams) {
        containers.put(id, grams);
    }

    void clear() {
        load = Optional.empty();
        containers.clear();
    }

    @Override
    public Component summary() {
        return Component.empty();
    }

    @Override
    public Component container(String containerId) {
        return Component.empty();
    }

    @Override
    public Optional<ContainerDetails.Load> load() {
        return load;
    }

    @Override
    public OptionalLong containerGrams(String containerId) {
        Long grams = containers.get(containerId);
        return grams == null ? OptionalLong.empty() : OptionalLong.of(grams);
    }
}
