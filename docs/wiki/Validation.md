# 验证记录

## 2026-12-06：滚轮高亮和按数量取出

`simple` 这一项里加了两段，全程是真的滚轮、鼠标键和键盘（XTest 注入）：

- 物品栏有空位时（`flat-wheel-pick.png`、`flat-take-bar.png`、`flat-take-whole.png`）：鼠标停在背篓的内景上，滚轮往下高亮第一件、往上绕到最后一件，再滚到夹具放的那组 32 个圆石；右键出数量条，默认 32。按住滑块拖到最左是 1、最右是 32、中间是一半上下，松开后再挪鼠标不变；打 `1` `2` 是 12，退格再打 `0` 是 10，滚轮下两格上一格是 9；Esc 只收数量条，页面还开着、库存没动、高亮还在。再开，打 10 回车，容器里剩 22、物品栏里 10；点「取消」不动库存；滑槽最左点一下再点「取出」，容器里剩 21、物品栏里 11。滚轮高亮到内层容器，右键出的数量条只有整件，打数字不变。鼠标离开这一块高亮就没了。没有高亮时右键内层容器收起、再右键展开它的块（内层容器在内景里一点都没露出来时这一小段不做，日志里有一行 `SIMPLE_PROBE skipped right-click on the inner pouch`）；点标题前的小三角同样收起、展开。
- 物品栏塞满、圆石那堆只差 3 个就满时（`flat-take-reject.png`；夹具命令 `vanilla-fixture tight`）：整组 21 个回车，整笔拒绝，容器里还是 21 个，物品栏里还是 61 个，拒绝原因和状态行都是「物品栏最多还能放 3 个」；把数量打成 3 再回车，容器里剩 18，物品栏里那堆正好 64。
- 带 `-PsmokeStyles` 时，高亮态和数量条开着这两个场面也逐套换六种风格，各出一张 `styled-wheel-pick-*.png`、`styled-take-bar-*.png`。
- 过程里另存一串 `op-NN-*.png`，日志里同名的 `SIMPLE_PROBE op` 行记着当时指针在窗口里的位置；操作片子是用这些图接的，指针按日志画上去，不是录屏。
- 专用服务端那一项跑的是同一段。
- 2026-12-06 两项各真跑一次都过：单机带 `-PsmokeStyles` 是 `SIMPLE_PROBE_OK 747 steps integrated`，98 张图（17 张 `flat-*`、21 张 `op-*`、60 张 `styled-*`）；专用服务端是 `SIMPLE_PROBE_OK 328 steps dedicated`，36 张图（15 张 `flat-*`、21 张 `op-*`）。「没有高亮时右键内层容器」那一小段两次都跑到了，日志里没有跳过的记录。
- 被拒绝之后另有一步核对悬停清单的下沿不超过状态行的上沿：清单盖住状态行时，拒绝原因只露得出前几个字。这一步没有单独跑负对照。
- 有一件亮着时，内景里只画这一件的框；这一条没有断言，靠看 `op-02-pick-first.png`、`op-03-pick-last.png`、`op-04-pick-stack.png` 核对。
- 负对照：把「取出」发出的数量改成不管选了多少都发整组，同一条命令停在「打 10 回车」那一步，报「容器里的圆石应当是 22 个，实际 0」。
- 截图里清单和数量条上的物品名是英文，因为验收客户端的语言是英文；这几处跟游戏语言走。

## 2026-12-06：简化视图换成界面框架的画法，逐套风格验收

`kz client <树> simple -- -PsmokeStyles`：在 `simple` 的步骤里，页面开着逐套换界面版本和主题（新版琉璃，旧版墨玉、宣纸、玄黄、深色、浅色），不关页、不重开，换完下一帧存一张 `styled-<场面>-<风格>.png`。场面八个：穿着三件容器、偏重、超载、快速存入之后、从容器取被拒绝、从格子存被拒绝、熔炉页、身上没有容器；共 48 张。

- 每张存完都从 PNG 里读栏框内侧一点的颜色，要落在这套主题面板色的渐变范围里（容差 8）；换风格前后还要求屏幕对象没换，证明是原地生效。
- 2026-12-06 真跑一次过：`SIMPLE_PROBE_OK 490 steps integrated`，13 张 `flat-*.png` 加 48 张 `styled-*.png`。不带 `-PsmokeStyles` 时步骤和以前一样（158 步）。
- 负对照：把栏的外框改回填原版灰 `#C6C6C6`，同一条命令停在第一张 `styled-worn-modern-glass.png` 的栏底核对上。
- 这一项只在单机内置服务端上跑；专用服务端那一项没有带 `-PsmokeStyles` 跑过。
- 换风格的 mp4 是用这 48 张里的图接起来的，不是录屏。

## 2026-12-05：简化视图验收加专用服务端一项

`kz client <树> simple-dedicated`：一次 Gradle 调用同时跑 `:server:runSmoke` 和 `:client:runSmoke`（`--parallel --max-workers=2 -PsmokeBoth -PsmokeMode=dedicated -PsmokeProbe=simple`），不经 `scripts/smoke.py`。

- 两端共用一个随机空闲端口；服务端的 `eula.txt`、`server.properties` 由构建脚本写进运行目录，世界名 `simple-full`，夹具照世界名给玩家穿上简化视图验收的那套容器。
- 客户端等服务端日志出现 `Done` 再起；客户端结束后，构建脚本按服务端写在运行目录里的 `server.pid` 把它收掉（正常情况下客户端一断开服务端就自己保存退出）。服务端堆上限 1.5G。
- `SimpleProbe` 连专用服务端时跑和单机相同的步骤，只少最后「身上没有容器」那一段：那一段要另开一个世界，专用服务端只有一个。所以 `flat-empty.png`、`flat-reject-slot.png` 两张只有单机出。
- 这一项同时起服务端和客户端，提交时要在命令前带 `KZ_NEED_MB=11000`（清单项自己不带额度，不带就按默认的 8500 过内存门）。
- 通过的记号是日志里的 `SIMPLE_PROBE_OK <步数> steps dedicated`；单机那一项打的是 `… steps integrated`，不会被当成专用服务端通过。
- 2026-12-06 两项各真跑一次都过：专用服务端 `SIMPLE_PROBE_OK 133 steps dedicated`（11 张图），单机 `SIMPLE_PROBE_OK 158 steps integrated`（13 张图）。差的 25 步就是「身上没有容器」那一段。

## 2026-11-02：验收夹具改用灵草囊

BS3D 删除草包、背篓、收纳箱，验收夹具的随身容器与地面放置容器由草包改为 BS3D 自带的 Bong 灵草囊（`bs3d:herb_pouch`，仍挂腰部右前）。正式代码不变。

Java 25 `test --rerun build compileSmokeJava :client:compileSmokeJava` 通过：附属客户端 **3 项**、服务端 **2 项**，无失败或跳过，日志为 `build/tabclean-test-build.log`。真实 Fabric 专服与 Xvfb 客户端两种模式通过，`build/smoke/1b7935e20427-dedicated/client/vanilla-ok.txt` 与 `build/smoke/1b7935e20427-integrated/client/vanilla-ok.txt` 的覆盖项与 2026-11-01 记录逐字相同，日志为 `build/tabclean-smoke.log`。

## 2026-11-01：迁移到 Minecraft 26.2 / Java 25

运行环境改为 Minecraft 26.2、Fabric Loader 0.20.1、Fabric API 0.161.0+26.2、owo 0.13.1+26.2、Java 25，构建使用 Gradle 9.8.0、Fabric Loom 1.19.3。功能、业务协议 **v2** 与保存格式不变，配套 BS3D 为同日迁移的 26.2 版本。

26.2 的界面先提取后绘制，钩子随之调整：

- 场景改在 `extractContents` 开头登记，位于原版纹理之后、控件与槽位之前。
- 背景裁接改为包住 `Screen.extractBackground` 的调用：暗幕只画一次，两段裁剪只画工作站纹理（新增 `StationHost.stationBackdrop`）。
- 人物画中画铺满整页、不加平移，命中缓存与鼠标同为屏幕坐标。
- 配方书组件不再公开，改由访问器读取展开状态。
- 创造页滚轮改在 `AbstractContainerScreen.mouseScrolled` 开头处理（创造页先调用父类）。
- 26.2 去掉了 `playNotifySound`，完成音效按其原实现只发给本玩家。

Java 25 `test build :client:compileSmokeJava :server:compileSmokeJava` 通过：附属客户端 **3 项**、服务端 **2 项**，共 **5 项测试**，与迁移前相同，无失败或跳过。两端安装产物为 `jar` 任务输出，均不含 smoke 夹具或 refmap；专服 JAR 不含客户端渲染或 owo 类。

真实 Fabric 专服与 Xvfb（llvmpipe 软件渲染）客户端联调两种模式均通过，覆盖项与 2026-10-30 记录相同：

- `build/smoke/cdc3e774147f-dedicated/client/vanilla-ok.txt`
- `build/smoke/97fb02c7ca1e-integrated/client/vanilla-ok.txt`（另含同世界重启后背包内容保留）

26.2 起，原版包在服务端包队列中按 tick 处理，聊天命令则直接进入主线程任务队列，两者先后不再有保证。探针原先关闭页面后立即用命令打开熔炉，新菜单会被随后处理的旧关闭包静默关掉。现在熔炉、箱子两步照 `REOPEN` 的做法，先等服务端确认旧页面已关再发命令。Fabric 自定义包与原版点击走同一包队列，产品代码的请求顺序不受影响。

五张截图（工作台、熔炉、箱子、E 页、地面模型）与 2026-10-31 的 1.20.1 截图对比：布局、人物、内景与槽位一致，天空多了云层（26.2 在渲染距离 2 时也绘制云）。本轮可见行数为默认 3 行，背景两段裁剪由 Pocket 附属迁移后的联调覆盖。未在 Windows 实例上验证。

## 2026-10-30：创造模式「物品栏」页签接入

为 Pocket 附属的创造页三维人物新增五个接入点：`StationHost.stationSupported`、`stationActive`、`stationMenuSlot`、`stationSharedCursor` 和 `stationClick`。另外新增创造页混入，以及 `SlotWrapper` 的真实槽访问器。说明见[接入与扩展](Extension-Guide.md)和[交互与支持范围](Interaction.md)。默认值保持原有行为：普通页面的页面槽就是菜单槽，光标由服务器同步。业务协议仍是 **v2**。

创造页「物品栏」页签上的行为：

- 槽位、模型和内景之间的拖动沿用即时事务，服务器侧执行的是玩家菜单。
- 本地光标携物时，点人物部位改为点击隐藏的原版装备槽，走原版创造写入。
- 点背包模型或内景只在本地提示；在场景内松开不会被当作丢出；这期间也不发送场景请求。

`StationPanel` 还有一处对所有页面生效：原地点一下槽位，改为经页面自身的 `slotClicked` 发出。普通页面最后调用的仍是同一个 `handleInventoryMouseClick`。

Java 17 离线 `test build :client:compileSmokeJava :server:compileSmokeJava` 通过，**5 项测试**无失败或跳过。日志为远程会话仓库的 `handoff/logs/bs3d-pocket-creative-vanilla-test-build.log`。

以默认 3 行重跑本仓库的完整联调，专服和单机都通过：

- `build/smoke/ffd15cedf1a3-dedicated/client/vanilla-ok.txt`
- `build/smoke/ffd15cedf1a3-integrated/client/vanilla-ok.txt`

日志为 `handoff/logs/bs3d-pocket-creative-vanilla-smoke.log`。创造页的真实客户端联调由 Pocket 附属覆盖：三维场景与紧凑窗口、头盔的事务穿脱、本地光标点模型穿戴、伪造写入被拒。记录见该附属的验证记录。

## 2026-10-30：玩家区可见行数与页面布局接入点

为 Pocket 附属新增了四个接入点：`PlayerInventoryRows`、`StationHost.stationLayout`、`StationHost.stationSlotVisible` 和 `SlotPosition`，说明见[接入与扩展](Extension-Guide.md)。默认行数为 3，所以不安装登记行数的附属时，玩家区和场景布局都不变。`StationPanel` 另有三处小调整，对所有页面生效：原版槽位上的右键交还原版处理（分堆）；人物区可以按住右键拖动旋转；拒绝原因改为贴在内景区域底边显示。业务协议仍是 **v2**。

Java 17 离线 `test build :client:compileSmokeJava :server:compileSmokeJava` 通过，**5 项测试**无失败或跳过。日志为远程会话仓库的 `handoff/logs/bs3d-pocket-vanilla-test-build.log`。

以默认 3 行重跑完整联调，专服和单机都通过：

- `build/smoke/89fefcf1b1b4-dedicated/client/vanilla-ok.txt`
- `build/smoke/89fefcf1b1b4-integrated/client/vanilla-ok.txt`

日志为 `handoff/logs/bs3d-pocket-vanilla-smoke.log`。重跑前，地面容器步骤在机器高负载时失败过两次（`handoff/logs/bs3d-pocket-vanilla-smoke-rerun.log`）。原因是开盖动画按帧推进，Xvfb 帧率低时固定 30 tick 不够。探针现在等内景实际渲染出来再拖动，产品代码未改。

可见行数设为 1 时的箱子页、紧凑 E 页和创造物品栏页签，由 Pocket 附属的真实客户端联调覆盖，记录见该附属的验证记录。

## 2026-10-30：即时拖放与双向快捷搬运

当前为未发布源码，业务协议 **v2**，配套 BS3D 业务协议 **v7**，两端须同步更新。Java 17 离线 `test build :client:compileSmokeJava :server:compileSmokeJava` 通过，附属客户端 **3 项**、服务端 **2 项**，共 **5 项测试**，无失败或跳过；配套 BS3D **130 项**、PA 摆动附属 **3 项**测试也通过。

使用最终 BS3D 生产 JAR，真实 Fabric 专服和 Xvfb 单机联调均通过：

- `build/smoke/ef7d1842ac61-dedicated/client/vanilla-ok.txt`
- `build/smoke/ef7d1842ac61-integrated/client/vanilla-ok.txt`

覆盖模型双手和内景拖放、原版合成扣料与产物、副手、即时拒绝及提交、幂等重放、伪造菜单／指纹／槽位／字段拒绝、熔炉、箱子、合盖模型自动放置、Shift 双向搬运、E 玩家页及地面容器；单机另验证同世界重启和已保存内容。成功回执无需客户端补点击，失败保留原库存。旧计时非零字段经真实 Protobuf 解码后被拒绝。

构建与烟测日志分别为远程会话仓库的 `handoff/logs/bs3d-instant-vanilla-test-build.log`、`handoff/logs/bs3d-instant-vanilla-smoke.log`。两端生产 JAR 不含 smoke 夹具，专服 JAR 不含客户端渲染或 owo 类；客户端与服务端 mixin 所引用的 refmap 均存在，`insertItem` 已映射到 intermediary。该轮 E 页验证的是原版 `InventoryScreen`；Pocket 紧凑 E 页的联调见上一节。本次未启动 Windows Native。

## 历史记录：2026-10-15

2026-10-15，未发布源码实现，API 未冻结。Framework 基线为 `b2f6e3021c40f052702d48301408b333b3ed378f`；配套 BS3D 为 `8f2f99c82545abeca2802f2acbf609bc105c087e`。

以下计时与取消行为仅说明当时版本。

### 已验证

- Java 17 `test build`：BS3D 共 100 项测试，附属 4 项，全部零失败。
- BS3D 的 7 项新增测试覆盖光标预览不写入、NBT 保留、取放守恒、过期修订、占格越界、占用光标、外部身份、嵌套自包含及容量不足。
- 附属测试覆盖场景布局退让，以及真实 Framework 路由拒绝把 S2C 状态当作 C2S 请求。
- 实际 Fabric 独服和单机均验证模型手部与内景拖入工作台、原版扣料及产物、副手接收、背包计时取消与完成、请求重放、伪造页面/指纹/槽位/未知字段拒绝、熔炉完成冶炼与取出、箱子物品存回背包。
- 单机还验证同世界关闭重开，背包内的四块木板和五块石头及修订号保持不变。
- README 截图来自真实客户端帧缓冲。Wiki 链接检查、空白检查通过；生产 JAR 不含 smoke，服务端 JAR 不含客户端渲染和 owo 类。

本次通过标记：

- `build/smoke/8a5bb36710a8-dedicated/client/vanilla-ok.txt`
- `build/smoke/768835de9026-integrated/client/vanilla-ok.txt`

## 验证边界

工作台、熔炉和箱子有真实端到端验收。其他列入支持表的原版菜单共用适配器并已编译，但尚未逐个手动操作验收；不宣称所有特殊控件都已穷尽验证。Windows Native 未启动；未发布正式 Release 或 Maven 制品，也未单独发布 GitHub Wiki。

光标交换沿用原版关闭与保存机制；没有进程崩溃时玩家与方块跨文件原子性的保证。配方书展开及狭窄分辨率的退让规则见[交互说明](Interaction.md)，身份和指纹约定见[通信契约](Protocol.md)。

## 重跑联调

`scripts/smoke.py` 在新的隔离目录启动 Linux Xvfb 客户端和本地专服，或单机内置服务器；不启动 Windows Native。测试夹具仅存在于 `smoke` 源集，生产 JAR 不包含夹具入口。

```bash
python3 scripts/smoke.py --mode both
```

参数 `--mode dedicated` / `integrated` 选择环境；`--port` 变更本地验收端口。脚本只管理自己创建的进程组，不处理已有游戏或服务器。日志、截图与通过标记留在 `build/smoke/`。运行期间不要在同一工作区执行另一轮构建，以免重写正在加载的类文件。
# 2026-11-03：原版菜单模型穿脱

未发布业务协议 v3，与包含穿戴接口的 BS3D v8 配套更新。新增 `DragTransfer.worn`，
共用 BS3D 模型命中与卸装菜单，服务端继续使用本仓的菜单／指纹／光标／回滚事务。
协议 ZIP 同时包含新增 import 所需的 `volume.proto`。

三仓组合构建通过；本仓 client 3 项、server 2 项测试通过。
Gear 客户端验收的无 PA `model-equipment-vanilla-i` 与含 PA `model-equipment-pa-j` 两轮均通过，
每轮 421 步、21 张截图（包含非 Vanilla 入口）。实际打开生存 E 页、服务器箱子页和创造库存页，
各自拖入／卸下战装套装和腰带，并验证右拖旋转；E 页另验证完整目录翻页、满库存拒绝和清空刷新。
截图已经人工查看；日志、XML 和哈希索引在 Gear 工作区 `build/model-equipment-review/`。

其他工作站沿用同一 StationPanel，未逐页重跑。未重跑专服、远程多人或 Windows Native。
创造页仅客户端光标仍提示先放进真实槽，实际验证的是服务器库存槽来源；没有允许客户端 NBT 创建库存。
最后缓存重复读取后已另跑构建／单测，真实截图对应该整理前的相同行为。

## 2026-11-03：创造类别页直接穿戴与接管复核

创造类别页现在可以把仅在光标上的装备直接拖到 BS3D 玩家模型。客户端先通过原版创造
授权包写入一个可见空槽，再提交真实槽的穿戴意图；库存满时保留光标和原库存。
BS3D 在候选副本内初始化新装备身份，来源校验仍使用原栈指纹，损坏的身份标签直接拒绝。

主会话独立复核并通过 Gear 的两组真实客户端操作：含 PA/Pocket，以及不含 PA/Pocket，
每组 455 个检查、24 张截图。覆盖独立页面、工作区、生存 E 页、箱子、创造库存页与类别页；
Gear 战甲和 BS3D 腰带直接穿戴后，服务端归属唯一，卸下只返回一个实物。
全部截图已查看。Gear、BS3D、Vanilla、Pocket 组合构建和单测最终通过。

原始命令和退出码保存在远程会话目录 `handoff/gear-wayfarer-owner-review/`。
含 PA/Pocket 的客户端通过标记为 Gear 的
`build/clienttest/owner-review-pa-pocket-3/result.txt`；该组合命令末尾因 Pocket 测试夹具编译失败
退出 1，修正后由 `gear-final-vanilla.json` 记录完整构建退出 0。
无 PA/Pocket 的客户端通过标记为 `build/clienttest/owner-review-vanilla-final/result.txt`。
没有更新正在运行的 Windows 实例；专服多人和其他工作站特殊控件未在本轮重跑。
