package dev.kizuna.bs3d.vanilla.server;

import com.google.protobuf.ByteString;
import dev.kizuna.backpack3d.api.WornAccessories;
import dev.kizuna.backpack3d.item.QuickSlots;
import dev.kizuna.backpack3d.protocol.PlayerSlots;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Cell;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotRef;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.SavedInventory;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerAccount;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.service.ContainerTree;
import dev.kizuna.backpack3d.service.CursorTransfer;
import dev.kizuna.bs3d.vanilla.mixin.ScreenHandlerAccess;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.BagDestination;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.MenuSlot;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.PlayerSlot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** 一次拖放在服务器调用内完成来源、背包交换和原版点击，失败恢复整份库存。 */
final class MenuTransfers {
    private static final int PLAYER_STORAGE_START = 9;
    private static final int PLAYER_STORAGE_END = 45;

    private MenuTransfers() {
        // 事务只使用当前服务器调用的快照，不保存跨 tick 状态。
    }

    static ItemStack apply(ServerPlayer player, ActionRequest action) {
        // 页面与操作身份由会话验证，这里统一验证来源、落点及库存回滚边界。
        var handler = player.containerMenu;
        long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
        if (revision != action.getInventoryRevision()) {
            throw new IllegalArgumentException("背包已变化，请重新选择物品");
        }
        DragTransfer transfer = action.getTransfer();
        // 产物槽一取出就触发原版 onTake（砂轮给经验、铁砧扣等级、合成退回剩余物），这些副作用回滚不了；
        // 落点先在取出前按将要取出的整栈核一遍，能拒的都在取出之前拒掉。
        Slot result = resultSource(player, transfer);
        if (result != null) {
            preflight(player, transfer, result.getItem());
        }
        var before = snapshot(player);
        var transaction = InventoryAccess.cursorTransaction(player);
        ItemStack moved = ItemStack.EMPTY;
        Item origin = null;
        try {
            if (transfer.hasItem() && transfer.hasBag()) {
                origin = stored(player, transfer.getItem());
            }
            if (takesOff(transfer)) {
                // 「脱掉」列表和整组取回同一条路：主人附属接管的穿戴物（夹板、绷带）取下后给的是它定的东西，可能什么也没有。
                moved = transaction.takeOff(
                        CursorTransfer.Request.take(action.getInventoryRevision(), transfer.getItem()));
            } else {
                take(player, transfer, action.getInventoryRevision(), transaction);
                moved = handler.getCarried().copy();
            }
            if (moved.isEmpty()) {
                throw new IllegalArgumentException("来源没有物品");
            }
            if (!handler.getCarried().isEmpty()) {
                put(player, transfer, transaction);
            }
            if (!handler.getCarried().isEmpty()) {
                if (!transfer.hasBag()) {
                    throw new IllegalArgumentException("目标槽位放不下整栈物品");
                }
                putBack(player, transfer, origin, transaction);
            }
            transaction.commit();
            return moved;
        } catch (RuntimeException failure) {
            if (result != null && !moved.isEmpty()) {
                settleTakenResult(player, before, moved);
            } else {
                restore(player, before);
            }
            throw failure;
        } finally {
            handler.sendAllDataToRemote();
            player.inventoryMenu.broadcastChanges();
        }
    }

    private static Item stored(ServerPlayer player, String id) {
        var current = InventoryAccess.snapshot(player);
        return new ContainerTree(player.registryAccess(), current.equipment(),
                new ArrayList<>(current.playerSlots()), new LinkedHashMap<>(current.ground())).items().stream()
                .filter(item -> item.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("物品已不存在"));
    }

    /** 背包里补满了同种物品、剩下的没有空位：剩下的放回取出它的地方；来源是光标时就留在光标上。 */
    private static void putBack(ServerPlayer player, DragTransfer transfer, Item origin,
                                InventoryAccess.CursorTransaction transaction) {
        var handler = player.containerMenu;
        ItemStack rest = handler.getCarried();
        switch (transfer.getSourceCase()) {
            case CURSOR -> {
                return;
            }
            case ITEM -> {
                long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
                transaction.exchange(CursorTransfer.Request.store(
                        revision, origin.getContainer(), origin.getCell(), origin.getOrientation()));
            }
            case SLOT -> {
                Slot slot = handler.getSlot(transfer.getSlot().getSlot());
                if (!slot.hasItem() && slot.mayPlace(rest)) {
                    handler.clicked(slot.index, 0, ContainerInput.PICKUP, player);
                }
            }
            case BODY -> {
                player.getInventory().setItem(transfer.getBody().getSlot(), rest.copy());
                handler.setCarried(ItemStack.EMPTY);
            }
            default -> throw new IllegalArgumentException("缺少物品来源");
        }
        if (!handler.getCarried().isEmpty()) {
            // 产物槽这类只出不进的格子收不回剩下的。
            throw new IllegalArgumentException("背包里放不下整组物品");
        }
    }

    private static boolean takesOff(DragTransfer transfer) {
        return transfer.getSourceCase() == DragTransfer.SourceCase.ITEM
                && transfer.getTargetCase() == DragTransfer.TargetCase.PLAYER_INVENTORY
                && transfer.getPlayerInventory();
    }

    private static Slot resultSource(ServerPlayer player, DragTransfer transfer) {
        // 原版产物槽：合成、砂轮、铁砧、锻造、切石、制图的结果容器，熔炉产物与村民交易产物。
        if (transfer.hasCursor() || transfer.getSourceCase() != DragTransfer.SourceCase.SLOT) {
            return null;
        }
        var source = menuSlot(player, transfer.getSlot());
        boolean result = source.container instanceof ResultContainer
                || source instanceof FurnaceResultSlot
                || source instanceof MerchantResultSlot;
        return result ? source : null;
    }

    private static void preflight(ServerPlayer player, DragTransfer transfer, ItemStack moving) {
        // 只核落点本身能否整栈接下；背包落点由 BS3D 事务在取出后核，失败时走 settleTakenResult。
        if (transfer.getTargetCase() == DragTransfer.TargetCase.DESTINATION) {
            requireWholeFit(menuSlot(player, transfer.getDestination()), moving);
        }
        if (transfer.getTargetCase() == DragTransfer.TargetCase.PLAYER_INVENTORY && !transfer.getPlayerInventory()) {
            throw new IllegalArgumentException("自动取出目标无效");
        }
    }

    private static void settleTakenResult(ServerPlayer player, Snapshot before, ItemStack taken) {
        // 产物已按原版规则取出（经验、等级、剩余物都已结算），工作站和原版回调的结果保持取出后的样子，
        // 只把没放成的那部分交还玩家，放不下的掉在脚边，和原版关页面时光标物品的去向相同。
        var handler = player.containerMenu;
        ItemStack remaining = handler.getCarried().copy();
        handler.setCarried(ItemStack.EMPTY);
        if (!((PlayerStorage) player).bs3d$getInventory().equals(before.data())) {
            // 已经换进 BS3D 背包、却在地面落盘时失败：退回背包和玩家槽位，整份产物交还玩家。
            for (int index = 0; index < before.player().size(); index++) {
                player.getInventory().setItem(index, before.player().get(index).copy());
            }
            ((PlayerStorage) player).bs3d$setInventory(before.data());
            remaining = taken.copy();
        }
        if (!remaining.isEmpty()) {
            player.getInventory().placeItemBackInInventory(remaining);
        }
    }

    private static Snapshot snapshot(ServerPlayer player) {
        // 所有栈都复制，原版 onSlotClick 对栈的原地修改也可以完整恢复。
        var account = new PlayerAccount(player);
        var handler = player.containerMenu;
        List<ItemStack> slots = handler.slots.stream().map(slot -> slot.getItem().copy()).toList();
        return new Snapshot(account.data(), account.inventory(), slots, handler.getCarried().copy());
    }

    private static void restore(ServerPlayer player, Snapshot snapshot) {
        // 先恢复菜单，再恢复原版玩家槽位，避免菜单中映射的玩家槽互相覆盖。
        var handler = player.containerMenu;
        for (int index = 0; index < snapshot.menu().size(); index++) {
            handler.getSlot(index).setByPlayer(snapshot.menu().get(index).copy());
        }
        for (int index = 0; index < snapshot.player().size(); index++) {
            player.getInventory().setItem(index, snapshot.player().get(index).copy());
        }
        ((PlayerStorage) player).bs3d$setInventory(snapshot.data());
        handler.setCarried(snapshot.cursor().copy());
    }

    private static void take(ServerPlayer player, DragTransfer transfer, long revision,
                             InventoryAccess.CursorTransaction transaction) {
        // 非光标来源必须从空光标开始，不能用拖放隐式交换已有光标物品。
        var handler = player.containerMenu;
        if (transfer.hasCursor()) {
            if (!transfer.getCursor()) {
                throw new IllegalArgumentException("光标来源无效");
            }
            return;
        }
        if (!handler.getCarried().isEmpty()) {
            throw new IllegalArgumentException("请先放下光标中的物品");
        }
        switch (transfer.getSourceCase()) {
            case ITEM -> transaction.exchange(CursorTransfer.Request.take(revision, transfer.getItem()));
            case SLOT -> takeSlot(player, menuSlot(player, transfer.getSlot()));
            case BODY -> takeBody(player, transfer.getBody());
            default -> throw new IllegalArgumentException("缺少物品来源");
        }
    }

    private static Slot menuSlot(ServerPlayer player, MenuSlot request) {
        // 指纹在点击前核对，不能把页面上已经更换的栈误当作原拖动来源或落点。
        var handler = player.containerMenu;
        int index = request.getSlot();
        if (index < 0 || index >= handler.slots.size()) {
            throw new IllegalArgumentException("原版槽位无效");
        }
        Slot slot = handler.getSlot(index);
        requireFingerprint(player, slot.getItem(), request.getFingerprint());
        return slot;
    }

    private static void requireFingerprint(ServerPlayer player, ItemStack stack, ByteString expected) {
        // 服务端读取真实栈，客户端只提供抓取时的摘要。
        if (!StackCodec.fingerprint(stack, player.registryAccess()).equals(expected)) {
            throw new IllegalArgumentException("槽位物品已变化");
        }
    }

    private static void takeSlot(ServerPlayer player, Slot slot) {
        // 合成结果、燃料和普通槽位都走原版点击，保留其取出权限与回调。
        if (!slot.mayPickup(player) || !slot.hasItem()) {
            throw new IllegalArgumentException("这个槽位不能取出物品");
        }
        player.containerMenu.clicked(slot.index, 0, ContainerInput.PICKUP, player);
    }

    private static void takeBody(ServerPlayer player, PlayerSlot request) {
        // 玩家模型使用 Inventory 槽号，绑定装备必须先验证卸装权限。
        int index = request.getSlot();
        if (!PlayerSlots.isInteractive(index, player.getInventory().getSelectedSlot())) {
            throw new IllegalArgumentException("来源不是当前双手或盔甲");
        }
        var stack = player.getInventory().getItem(index);
        requireFingerprint(player, stack, request.getFingerprint());
        if (PlayerSlots.bindingLocked(index, stack, player.isCreative())) {
            throw new IllegalArgumentException("绑定诅咒装备不能取下");
        }
        PlayerCursor.click(player, request);
    }

    private static void put(ServerPlayer player, DragTransfer transfer,
                            InventoryAccess.CursorTransaction transaction) {
        // 快捷取出直接复用原版 insertItem；普通落点执行一次原版左键点击。
        switch (transfer.getTargetCase()) {
            case BAG -> {
                long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
                transaction.exchange(destination(revision, transfer.getBag()));
            }
            case DESTINATION -> putSlot(player, menuSlot(player, transfer.getDestination()));
            case WORN -> {
                long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
                transaction.exchange(CursorTransfer.Request.wear(revision, transfer.getWorn()));
            }
            case QUICK -> putQuick(player, transfer.getQuick());
            case BODY_DESTINATION -> PlayerCursor.click(player, transfer.getBodyDestination());
            case PLAYER_INVENTORY -> {
                if (!transfer.getPlayerInventory()) {
                    throw new IllegalArgumentException("自动取出目标无效");
                }
                var cursor = player.containerMenu.getCarried();
                ((ScreenHandlerAccess) player.inventoryMenu).bs3dVanilla$insertItem(
                        cursor, PLAYER_STORAGE_START, PLAYER_STORAGE_END, false /* fromLast */);
                if (!cursor.isEmpty()) {
                    // 并堆和空格都用完了还剩：整组不搬，调用方回滚；原因单独写，不和「目标槽位」混在一起。
                    throw new IllegalArgumentException("物品栏没有空位");
                }
            }
            default -> throw new IllegalArgumentException("缺少物品落点");
        }
    }

    private static void putQuick(ServerPlayer player, QuickSlotRef target) {
        // 整栈放进身上挂件的一格：空格直接放，同种没满就并进去，不交换、不拆分。
        var handler = player.containerMenu;
        ItemStack moving = handler.getCarried();
        var data = ((PlayerStorage) player).bs3d$getInventory();
        var accessory = new ContainerTree(player.registryAccess(), data, new ArrayList<>()).accessories().stream()
                .filter(worn -> worn.getId().equals(target.getAccessory()) && !worn.getSling())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("挂件不在身上"));
        if (target.getSlot() < 0 || target.getSlot() >= accessory.getSlotsCount()) {
            throw new IllegalArgumentException("挂件没有这一格");
        }
        var slot = accessory.getSlots(target.getSlot());
        if (!QuickSlots.accepts(slot.getSpec(), moving)) {
            throw new IllegalArgumentException("这一格不收这种物品");
        }
        ItemStack held = slot.getStackNbt().isEmpty()
                ? ItemStack.EMPTY : StackCodec.decode(slot.getStackNbt(), player.registryAccess());
        if (!QuickSlots.fits(slot.getSpec(), held, moving)) {
            throw new IllegalArgumentException(held.isEmpty() ? "这一格放不下" : "这一格已经有东西了");
        }
        ItemStack next = moving.copyWithCount(held.getCount() + moving.getCount());
        if (!WornAccessories.replace(player, target.getAccessory(), target.getSlot(), held, next)) {
            throw new IllegalArgumentException("背包已变化，请重新选择物品");
        }
        handler.setCarried(ItemStack.EMPTY);
    }

    private static void putSlot(ServerPlayer player, Slot slot) {
        // 拒绝交换和部分存入，确保整个拖动物品只有一个确定归属。
        var handler = player.containerMenu;
        requireWholeFit(slot, handler.getCarried());
        handler.clicked(slot.index, 0, ContainerInput.PICKUP, player);
    }

    private static void requireWholeFit(Slot slot, ItemStack moving) {
        ItemStack existing = slot.getItem();
        if (!slot.mayPlace(moving)
                || !existing.isEmpty() && !ItemStack.isSameItemSameComponents(existing, moving)
                || existing.getCount() + moving.getCount() > slot.getMaxStackSize(moving)) {
            throw new IllegalArgumentException("目标槽位放不下整栈物品");
        }
    }

    static CursorTransfer.Request destination(long revision, BagDestination destination) {
        // 自动寻位由容器树处理，精确格位只在手动内景放置时传入。
        if (destination.getAutoPlace() && destination.getAnyOrientation()) {
            // 快速存入：先按原朝向找，放不下再试其余朝向；指定了优先容器就先试它。
            return CursorTransfer.Request.autoStoreAnyOrientation(
                    revision, destination.getContainer(), destination.getOrientation(), destination.getPreferred());
        }
        if (destination.getAnyOrientation() || !destination.getPreferred().isEmpty()) {
            throw new IllegalArgumentException("试遍朝向和优先容器只能用在自动寻位上");
        }
        if (destination.getAutoPlace()) {
            return CursorTransfer.Request.autoStore(revision, destination.getContainer(), destination.getOrientation());
        }
        var cell = Cell.newBuilder()
                .setX(destination.getX())
                .setY(destination.getY())
                .setZ(destination.getZ())
                .build();
        return CursorTransfer.Request.store(revision, destination.getContainer(), cell, destination.getOrientation());
    }

    private record Snapshot(SavedInventory data, List<ItemStack> player, List<ItemStack> menu, ItemStack cursor) {}
}
