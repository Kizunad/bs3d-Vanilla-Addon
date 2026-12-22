package dev.kizuna.bs3d.vanilla.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WornLidsTest {
    private final List<String> sent = new ArrayList<>();
    private boolean ready = true;
    private final WornLids lids = new WornLids(() -> ready, (id, open) -> sent.add((open ? "+" : "-") + id));

    @Test
    void sendsOnlyChanges() {
        // 每帧都报，但同样的集合不重发；换了哪只只发那一只的开和合。
        lids.show(Set.of("a", "b"));
        assertEquals(Set.of("+a", "+b"), Set.copyOf(sent));
        sent.clear();
        lids.show(Set.of("a", "b"));
        assertEquals(List.of(), sent);
        lids.show(Set.of("b", "c"));
        // 先合后开：合掉的那只不会和新开的挤过服务器的上限。
        assertEquals(List.of("-a", "+c"), sent);
    }

    @Test
    void closeAllSendsOneEmptyCloseOnlyWhenSomethingIsOpen() {
        lids.closeAll();
        assertEquals(List.of(), sent);
        lids.show(Set.of("a"));
        lids.closeAll();
        assertEquals(List.of("+a", "-"), sent);
        // 合上后再开同一只要重新发。
        lids.show(Set.of("a"));
        assertEquals(List.of("+a", "-", "+a"), sent);
    }

    @Test
    void waitsUntilReady() {
        // 会话还没就绪时不记成已发，就绪后的第一帧补发。
        ready = false;
        lids.show(Set.of("a"));
        assertEquals(List.of(), sent);
        ready = true;
        lids.show(Set.of("a"));
        assertEquals(List.of("+a"), sent);
    }

    @Test
    void wornKeepsOnlyContainersOnTheBody() {
        var containers = List.of(
                Container.newBuilder().setId("waist").setWorn(true).build(),
                Container.newBuilder().setId("held").build(),
                Container.newBuilder().setId("back").setWorn(true).build());
        assertEquals(Set.of("waist", "back"), WornLids.worn(containers));
    }
}
