package dev.kizuna.bs3d.vanilla.client;

import com.google.protobuf.Message;

import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.bs3d.vanilla.protocol.RecipeMaterials;
import dev.kizuna.bs3d.vanilla.protocol.VanillaMessages;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.MenuState;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.Status;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.SubscribeRequest;
import dev.kizuna.inventoryui.client.ClientBindings;
import dev.kizuna.inventoryui.client.ClientModule;
import dev.kizuna.inventoryui.client.ClientRuntime;
import dev.kizuna.inventoryui.client.status.StatusBlockers;
import dev.kizuna.inventoryui.client.status.StatusLayout.Area;
import dev.kizuna.inventoryui.protocol.UiMessageRouter;
import dev.kizuna.inventoryui.protocol.UiWire;
import dev.kizuna.inventoryui.registry.FrameworkCatalog;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.StackedItemContents;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** 客户端只发送引用与指纹，光标栈和槽位内容始终由服务器同步。 */
public final class VanillaClient implements ClientModule {
    private static VanillaClient instance;
    private VolumeModule volume;
    private ClientRuntime runtime;
    private MenuState state = MenuState.getDefaultInstance();
    private String pending = "";
    private int pendingMenuSlot = -1;
    /** 框架对没协商成的消息给的错误码。 */
    private static final String NOT_READY = "NOT_READY";
    private String error = "";
    private long generation;
    private boolean openedByKey;
    /** 在途操作的来源是容器里的哪件物品；来源不是容器里的物品时为空串。 */
    private String pendingItem = "";
    private Rejection rejection = Rejection.NONE;
    private BagTake bagTake = BagTake.NONE;
    /** 简化视图的入口：打开带随身容器栏的玩家背包页。整个客户端只有这一个，BS3D 只登记一次。 */
    private final VolumeModule.SimplePage simplePage = new VolumeModule.SimplePage() {
        @Override
        public boolean available(Minecraft client) {
            // 创造模式物品栏没有简化视图；骑着带箱子的坐骑时背包页由服务器决定，也不走这里。
            return client.player != null
                    && client.gameMode != null
                    && !client.player.hasInfiniteMaterials()
                    && !client.gameMode.isServerControlledInventory();
        }

        @Override
        public void open(Minecraft client) {
            // 和原版按背包键开页是同一条路，只多记一笔「这页是打开背包键开的」。
            openedByKey = true;
            client.getTutorial().onOpenInventory();
            client.gui.setScreen(new InventoryScreen(client.player));
        }
    };

    /** 新建的页面问一次：它是不是打开背包键刚开出来的。问过即清。 */
    boolean takeOpenedByKey() {
        boolean value = openedByKey;
        openedByKey = false;
        return value;
    }

    public static VanillaClient instance() {
        return instance;
    }

    public VolumeModule volume() {
        return volume;
    }

    public MenuState state() {
        return state;
    }

    public boolean busy() {
        // 客户端只等待终态回执，不维护服务器执行进度。
        return !pending.isEmpty();
    }

    public boolean pendingMenuSlot(int slot) {
        // 原版槽位保留来源占位，收到终态后恢复原版绘制。
        return !pending.isEmpty() && pendingMenuSlot == slot;
    }

    public String detail() {
        return error.isEmpty() ? state.getDetail() : error;
    }

    public void reject(String reason) {
        // 页面在本地拒绝的操作同样显示在反馈行，下一次提交意图时清除。
        error = reason;
        rejected(-1, "", reason);
    }

    /**
     * 最近一次被拒绝的操作。页面每帧看 serial 变没变，变了就出一次反馈（抖动、红边、失败声）。
     *
     * @param serial 每拒绝一次加一；0 表示这次连接里还没有过
     * @param menuSlot 来源是原版格子时它在菜单里的槽号，否则为 -1
     * @param item 来源是容器里的物品时它的实例号，否则为空串
     * @param detail 原因
     */
    public record Rejection(long serial, int menuSlot, String item, String detail) {
        static final Rejection NONE = new Rejection(0, -1, "", "");
    }

    public Rejection rejection() {
        return rejection;
    }

    /**
     * 最近一次点配方时从随身容器取了料。页面按 serial 变没变决定要不要提示。
     *
     * @param serial 每取一次加一；0 表示这次连接里还没有过
     * @param count 这一次从随身容器取了几件
     */
    public record BagTake(long serial, int count) {
        static final BagTake NONE = new BagTake(0, 0);
    }

    public BagTake bagTake() {
        return bagTake;
    }

    private void rejected(int menuSlot, String item, String detail) {
        rejection = new Rejection(rejection.serial() + 1, menuSlot, item, detail);
    }

    @Override
    public FrameworkCatalog.Module definition() {
        return FrameworkCatalog.Module.of(VanillaMessages.MODULE, Set.of("bs3d:inventory"));
    }

    @Override
    public void register(ClientBindings bindings) {
        // 取 Fabric 已创建的 BS3D 实例，不能 new 第二份模块、快照或模型注册表。
        instance = this;
        StatusBlockers.register(VanillaClient::statusBlockers);
        volume =
                FabricLoader.getInstance()
                        .getEntrypoints("kizuna_inventory_ui", ClientModule.class)
                        .stream()
                        .filter(VolumeModule.class::isInstance)
                        .map(VolumeModule.class::cast)
                        .findFirst()
                        .orElseThrow();
        volume.simplePage(simplePage);
        bind(
                bindings,
                VanillaMessages.SUBSCRIBE,
                SubscribeRequest.getDefaultInstance(),
                UiMessageRouter.Direction.CLIENT_TO_SERVER,
                null);
        bind(
                bindings,
                VanillaMessages.ACTION,
                ActionRequest.getDefaultInstance(),
                UiMessageRouter.Direction.CLIENT_TO_SERVER,
                null);
        bind(
                bindings,
                VanillaMessages.STATE,
                MenuState.getDefaultInstance(),
                UiMessageRouter.Direction.SERVER_TO_CLIENT,
                this::accept);

    }

    private static List<Area> statusBlockers(Screen screen) {
        // 只查询当前页面已有的面板，不为未接入的页面创建场景。
        if (!(screen instanceof StationHost host)) {
            return List.of();
        }
        StationPanel panel = host.stationPanel();
        if (panel == null) {
            return List.of();
        }
        return panel.statusBlockers();
    }

    private static <T extends Message> void bind(
            ClientBindings bindings,
            String id,
            T sample,
            UiMessageRouter.Direction direction,
            Consumer<T> receiver) {
        @SuppressWarnings("unchecked")
        Class<T> type = (Class<T>) sample.getClass();
        var contract =
                new UiMessageRouter.Contract<>(
                        VanillaMessages.MODULE,
                        id,
                        VanillaMessages.VERSION,
                        direction,
                        type,
                        receiver);
        UiWire.Codec<T> codec = UiWire.Codec.protobuf(sample, value -> value, VanillaMessages::validatePayload);
        bindings.message(new UiWire.Contract<>(contract, codec, false /* required */));
    }

    @Override
    public void protocolReady(ClientRuntime runtime) {
        this.runtime = runtime;
        long current = generation;
        // 缺少服务器附属时保持原版页面；可选能力失败不伪造本地可用库存。
        runtime.protocol()
                .request(
                        VanillaMessages.SUBSCRIBE,
                        SubscribeRequest.getDefaultInstance(),
                        System.currentTimeMillis())
                .thenAccept(
                        result -> {
                            if (current == generation && !result.accepted()) {
                                notEnabled(result.code());
                            }
                        });
    }

    /** 随身容器里的材料按哪一版算的；服务器没有本附属时为 -1，配方书只算原版物品栏。 */
    public long materialsRevision() {
        return runtime == null || state.getMenu().isEmpty() ? -1 : volume.state().getRevision();
    }

    /** 把随身容器里能当材料的东西计入 contents，规则和服务端取料相同；返回按哪一版算的。 */
    public long countMaterials(StackedItemContents contents) {
        long revision = materialsRevision();
        if (revision >= 0) {
            var bags = volume.state().getContainersList().stream()
                    .map(Container::getId).collect(Collectors.toSet());
            for (var item : volume.state().getItemsList()) {
                var stack = volume.stack(item.getId());
                if (bags.contains(item.getContainer()) && !onGround(item.getContainer())
                        && RecipeMaterials.usable(stack)) {
                    contents.accountStack(stack);
                }
            }
        }
        return revision;
    }

    private boolean onGround(String container) {
        // 地面背包里套着的容器自己不带 grounded，要沿上级找到根。
        var bags = volume.state().getContainersList();
        for (String id = container; !id.isEmpty();) {
            String current = id;
            var bag = bags.stream().filter(entry -> entry.getId().equals(current)).findFirst();
            if (bag.isEmpty()) {
                return false;
            }
            if (bag.get().getGrounded()) {
                return true;
            }
            id = bag.get().getParent();
        }
        return false;
    }

    private void notEnabled(String code) {
        // 服务器没装本附属，或两端业务版本不同：框架协商时都会略去这组可选消息，订阅得到 NOT_READY，两种情况分不开。
        // 侧栏这时不出现，原因写进聊天栏，每次连上服务器说一遍。
        error = NOT_READY.equals(code) ? I18n.get("bs3d_vanilla.status.version_mismatch")
                : I18n.get("bs3d_vanilla.status.not_enabled", code);
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.literal(error));
        }
    }

    public boolean ready(AbstractContainerScreen<?> screen) {
        return runtime != null
                && !state.getMenu().isEmpty()
                && screen.getMenu().containerId == state.getSyncId();
    }

    public boolean action(AbstractContainerScreen<?> screen, Consumer<ActionRequest.Builder> fill) {
        // 等到当前页面协商完成再发意图；请求不携带 NBT 或客户端生成的物品数量。
        if (!ready(screen) || busy() || volume.busy()) {
            return false;
        }
        var request = base(screen);
        fill.accept(request);
        pending = request.getOperation();
        var transfer = request.getTransfer();
        if (transfer.hasSlot()) {
            pendingMenuSlot = transfer.getSlot().getSlot();
        }
        pendingItem = transfer.hasItem() ? transfer.getItem()
                : request.hasTakeCount() ? request.getTakeCount().getItem() : request.getTakeItem();
        if (transfer.hasItem()) {
            volume.showPendingPreview(transfer.getItem());
        } else if (transfer.hasBody()) {
            volume.showPendingPreview(VolumeModule.playerSlotPreviewId(transfer.getBody().getSlot()));
        }
        error = "";
        send(request.build());
        return true;
    }

    private ActionRequest.Builder base(AbstractContainerScreen<?> screen) {
        return ActionRequest.newBuilder()
                .setMenu(state.getMenu())
                .setSyncId(screen.getMenu().containerId)
                .setOperation(UUID.randomUUID().toString())
                .setInventoryRevision(volume.state().getRevision())
                .setCursorFingerprint(
                        StackCodec.fingerprint(
                                screen.getMenu().getCarried(), Minecraft.getInstance().player.registryAccess()));
    }

    private void send(ActionRequest request) {
        // 同一请求携带完整落点，失败回执负责恢复来源占位。
        long current = generation;
        runtime.protocol()
                .request(VanillaMessages.ACTION, request, System.currentTimeMillis())
                .thenAccept(
                        result -> {
                            // 原页面被关掉后不再执行排队的原版点击，失败时也必须清理拖动捕获。
                            if (current == generation
                                    && !result.accepted()
                                    && pending.equals(request.getOperation())) {
                                pending = "";
                                error = I18n.get("bs3d_vanilla.status.not_submitted", result.code());
                                rejected(pendingMenuSlot, pendingItem, error);
                                clearPendingPreview();
                            }
                        });
    }

    private void accept(MenuState next) {
        // 页面身份变化先清理旧拖放；迟到的旧操作结果不能落入新页面的槽位。
        if (!next.getMenu().equals(state.getMenu())) {
            pending = "";
            clearPendingPreview();
        }
        state = next;
        if (next.getBagMaterials() > 0) {
            bagTake = new BagTake(bagTake.serial() + 1, next.getBagMaterials());
        }
        if (next.getOperation().isEmpty()) {
            return;
        }
        if (next.getOperation().equals(pending)) {
            pending = "";
            if (next.getStatus() == Status.REJECTED) {
                rejected(pendingMenuSlot, pendingItem, next.getDetail());
            }
            clearPendingPreview();
        }
    }

    private void clearPendingPreview() {
        // 终态或页面更换后恢复来源占位，不再执行排队的落点点击。
        volume.clearPendingPreview();
        pendingMenuSlot = -1;
        pendingItem = "";
    }

    @Override
    public void disconnected(ClientRuntime runtime) {
        // 更换连接身份并清空捕获，上一世界的异步回执不能恢复旧页面。
        generation++;
        pending = "";
        state = MenuState.getDefaultInstance();
        this.runtime = null;
        error = "";
        rejection = Rejection.NONE;
        bagTake = BagTake.NONE;
    }
}
