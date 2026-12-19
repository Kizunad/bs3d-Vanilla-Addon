# 通信契约

业务源为 `shared/src/main/proto/vanilla.proto`，包 `kizuna.bs3d.vanilla.v1`，业务版本 6。外层复用 Framework wire v2，模块 `bs3d_vanilla:menus`，不注册额外网络通道。两端须同步更新，并使用业务协议 v9 的 BS3D 未发布源码。

两端业务版本不同时，框架协商会略去本模块的全部消息（它们是可选能力），基础背包照常可用；原版页面的 3D 侧栏不出现，客户端在聊天栏提示「没有安装或版本不一致，请更新到同一版本」。服务器没装本附属时是同一条提示。

| 消息 | 方向 | 内容 |
| --- | --- | --- |
| `bs3d_vanilla:subscribe` | C2S | 空 `SubscribeRequest`，只订阅自己的已认证连接 |
| `bs3d_vanilla:action` | C2S | `ActionRequest`，引用当前菜单与真实来源，包含来源与最终落点 |
| `bs3d_vanilla:state` | S2C | `MenuState`，页面身份与终态回执 |

三项能力均为可选；服务端未安装时仍可使用基础库存和原版菜单。

## 请求身份

`menu` 是服务端为每次原版页面生成的 UUID，与可循环复用的原版 `sync_id` 同时校验。`operation` 是客户端生成的 UUID，用于当前页面内的幂等收据，不是认证凭据。服务端连接绑定玩家，协议不能指定另一个玩家或远程方块位置。

`cursor_fingerprint` 是 BS3D `StackCodec.fingerprint(ItemStack)`：非空栈使用规范 NBT 的 SHA-256，空栈使用空字节序列的 SHA-256。只用于内容对拍，不能用指纹创建物品。`inventory_revision` 为 BS3D 保存修订号，执行背包转移前校验。

`oneof action`：

- `transfer`：原版槽位/模型部位/内景/光标来源，以及原版槽位/部位/容器/穿戴/自动原版库存落点。容器收纳使用 auto_place；随身快捷目标为 carried。`BagDestination.any_orientation`（字段 7）让服务端在原朝向放不下时试其余朝向，`BagDestination.preferred`（字段 8）是随身自动存入时先试的容器 UUID；两个字段只能和 auto_place 一起用，否则拒绝「试遍朝向和优先容器只能用在自动寻位上」。含义与 BS3D `MoveRequest` 的同名字段一致。落点是自动原版库存而物品栏放不完时拒绝「物品栏没有空位」，物品留在容器里。
- `take_count`（业务版本 5 新增）：`TakeCount { item, count }`，从随身容器的一组普通物品里取出 `count` 个直接进物品栏，不经过光标；光标上带着物品时拒绝「请先放下光标中的物品」。服务端调 BS3D 的 `InventoryAccess.takeStored`：先并进同种没满的栈，再占空格；剩下的留在原格位，实例 UUID 不变。物品栏放不下 `count` 个时整笔拒绝，原因是「物品栏最多还能放 N 个」（一个都放不下是「物品栏没有空位」），不少取。容器、穿戴物品和地面背包里的物品不走这里，客户端对它们仍发 `transfer` 的 `item → player_inventory` 整组取回。
- `open_scene`：当前页面首次显示场景时申请附近地面根的访问租约，不携带容器 UUID 或世界坐标。关闭页面释放租约。
- `take_item`：随身树中的物品实例 UUID，取出整栈到空光标。
- `store_cursor`：容器 UUID、X/Y/Z 格坐标及 0..23 朝向，存入整个真实光标栈。
- `player_slot`：当前主手、副手或盔甲的 Inventory 槽号与栈指纹。执行原版左键点击语义，不绕过装备规则。
- `cancel_operation`：兼容空操作，即时事务不存在取消阶段。

服务端拒绝未知字段、失效页面、无效身份、错误指纹、非身体槽位、不可用玩家及容器；背包体积、嵌套、重复实例身份由 BS3D 重新验证。

`DragTransfer.target.worn` 为新增字段 9，类型复用 BS3D `volume.proto` 的 `Placement`。
客户端只指定声明层或合法容器挂点，不上传骨名或物品 NBT；服务端用
`CursorTransfer.Request.wear` 验证真实来源、全部占层和原版甲互斥。
右键模型卸装使用已有 `item → player_inventory` 事务；空间不足时整件回滚，
包括嵌套内容。创造页只在客户端的光标栈仍须先放进真实槽位，不能凭展示栈创建库存。

`DragTransfer.target.quick`（字段 10，业务版本 6 新增）把整组物品放进身上挂件的一格，类型复用 BS3D 的 `QuickSlotRef`
（挂件实例 ID 加格序）。过滤、上限和格里现有的东西都由服务端读真实库存核对：不收时拒绝「这一格不收这种物品」，
已有别的东西或叠不下时拒绝「这一格已经有东西了」，不交换、不拆分，物品留在原处。直挂的弓弩没有可放东西的格。

`MenuState.bag_materials`（字段 8，业务版本 6 新增）只在点配方、服务端刚从随身容器取完料时带一次，值是取了几件；客户端据此出提示，不据此改库存。

每个页面缓存最近 128 个操作收据。相同请求重发只返回原收据，不再次取物；同号不同参数拒绝。跨页面请求因 `menu` 改变而失效。客户端不能把 S2C 状态作为 C2S 请求提交。

## 状态与原版同步

`CLOSED` 表示没有适配菜单；玩家或工作站菜单为 READY。请求同一调用内完成，返回 COMPLETED 或 REJECTED。旧 RUNNING=2 和 MenuState 字段号 5/6（elapsed_ticks/duration_ticks）保留不复用，非零旧计时或未知阶段解码拒绝。

拖放请求携带来源和最终落点，服务端先交换 BS3D 与唯一原版光标，再执行一次原版点击，失败恢复菜单、玩家和 BS3D 库存。地面栈在完整落点成功前只修改候选，最终空光标时再通过 BS3D 日志同时提交玩家与地面目录；不允许把地面物品单独取到待保存光标。自动取回复用原版 insertItem；成功后统一同步槽位和终态，客户端不再等待回执补发点击。来源指纹、页面、业务修订和幂等收据保持有效。

原版槽位、配方书、燃烧进度和按钮继续走 Minecraft 协议。保存沿用原版玩家与方块生命周期，不声明玩家存档与世界方块在进程崩溃时具有跨文件原子提交能力。BS3D 独立即时转移的玩家原子保存及地面日志格式不变。
