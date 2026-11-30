package cn.blockforge.generated.schematicrestock;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.common.ItemAbilities;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * <b>幽灵去皮引擎（1.1.0 新增，服务端）。</b>
 *
 * <p>阶段 A 搬运榨干现货仍有缺口的品种里，凡是出现在 {@link StripMap} 反查表上的（= 当前
 * 游戏环境里真实存在斧子去皮映射的），从这里补一条不碰世界的加工路：从已标记材料箱
 * （{@link ChestIndex} 管辖，绝不含输出箱）取出对应的未去皮原木/木头/菌柄，用玩家身上的
 * 合格斧子当媒介，在内存里按实际映射换成去皮产物，走既有安全存放投放。</p>
 *
 * <h3>为什么叫"幽灵"</h3>
 * <p>全程 {@code setBlock}/{@code Item.useOn}/方块实体/掉落物一个都不碰：转换只是
 * {@code AxeItem.getAxeStrippingState()} 这张查表结果的物品化。不开 GUI、不生成实体、
 * 世界方块零改动 —— 与 {@link GhostCraftEngine} 同一家族、同一套纪律。</p>
 *
 * <h3>每件转换的严格顺序（用户口径：取料→扣耐久→交付之间不许黑料、不许白给）</h3>
 * <ol>
 *   <li>选来源：反查表按注册表 id 的固定顺序，缓存报缺先物理复扫（r22 同款纪律，每种至多一次）；</li>
 *   <li>选斧子（确定性，见下）；</li>
 *   <li>索引<b>模拟</b>取 1 件原料 —— 容器拒提取就地记 SRC_LOCKED，不硬抢；</li>
 *   <li>{@link StorageTargets#find} <b>模拟</b>找落处 —— 没有落处就<b>一件都不取</b>收手（NO_SPACE）；</li>
 *   <li>真实取 1 件（索引自带逐格实测，箱被改动则本次 0 件 → 本手改期）；</li>
 *   <li>扣耐久：原版链路 {@code ItemStack.hurtAndBreak} → {@code Item.damageItem} 钩子 →
 *       {@code EnchantmentHelper.processDurabilityChange} —— Unbreaking 按原版规则生效；
 *       斧子破碎的槽位清空由原版自己完成，本引擎一秒钟都不碰玩家槽位对象。
 *       钩子抛异常：原料已耗、产物照常交付（白赚一次去皮的是斧子，黑不了料），异常进日志；</li>
 *   <li>交付 1 件：随身存放处（计入投料账本）→ 输出箱 → limbo 挂账，三段式与幽灵合成完全同口径；</li>
 *   <li>缺口件数按"离开流程"抵账（closed），投料账本只认进随身存放处的件数（credited）——
 *       塞进 limbo 的绝不提前记成补料成功，也绝不清空（会话收尾还会再安置）。</li>
 * </ol>
 * <p>任何时刻手里悬着的原料至多 <b>1 件</b>；确定性失败（无来源 / 无合格斧子 / 放不下）当场收手
 * 交给后续路径，绝不排回队尾空转。</p>
 *
 * <h3>斧子规则（只在主物品栏 36 格 + 副手里找，不扫盔甲栏 / Curios / 容器）</h3>
 * <ul>
 *   <li>判定只认 {@code ItemStack.canPerformAction(ItemAbilities.AXE_STRIP)} —— 尊重能力声明，
 *       明确不支持去皮的工具（哪怕继承了 AxeItem）一律不算；反之模组自定义的合格去皮工具
 *       （声明了该能力）自动能用；</li>
 *   <li>原版木/石/铁/金斧 = 允许损耗至损坏组，永远优先；</li>
 *   <li>钻石/下界合金/模组斧 = 保护组：单次最坏扣 1 点后剩余耐久必须仍 ≥
 *       {@link SR#STRIP_PROTECT_MIN_REMAIN}（即选择时至少 51 点，正好 50 不可用）；
 *       没有耐久概念的（max≤0）不用；</li>
 *   <li>同组内优先剩余耐久较少的（快坏的先用掉），平手按固定扫描顺序：主物品栏后排 9..35 →
 *       快捷栏 0..8 → 副手。项目此前没有任何工具选择顺序，这套是本功能新定的，之后照旧复用。</li>
 * </ul>
 *
 * <h3>兼容边界（对用户口径：标准映射兼容 ≠ 所有模组完全兼容）</h3>
 * <p>凡走 {@code getAxeStrippingState}（原版表 + {@code neoforge:strippables} 数据映射）的去皮对
 * 都在覆盖范围内。模组若用<b>重写的 useOn</b> 做特殊去皮（自定义产出/额外消耗），本引擎
 * 认不出那张私有表 —— 那种方块会按现有逻辑落到「查无配方/缺料」，不会误产任何东西。</p>
 */
public final class GhostStripEngine {

    private GhostStripEngine() {}

    // ==================== 任务 ====================

    /** 一个"可由斧子去皮补齐"的品种，跨 tick 持有自己的缺口与实扫/锁定状态。 */
    public static final class Job {
        private final String targetId;
        private final Item target;
        private final List<Item> sources;
        private int remaining;
        /** 已物理复扫过（实扫零 = 箱里真没这种原木）的来源，免重复扫。 */
        final Set<Item> swept = new HashSet<>();
        /** 有缓存件数却拒提取（只读格口一类）的来源，本任务内跳过。 */
        final Set<Item> locked = new HashSet<>();
        private boolean firstLinePrinted;

        private Job(String targetId, Item target, List<Item> sources, int remaining) {
            this.targetId = targetId;
            this.target = target;
            this.sources = List.copyOf(sources);
            this.remaining = Math.max(0, remaining);
        }

        public String targetId() { return targetId; }
        public Item target() { return target; }
        public int remaining() { return remaining; }
    }

    /** @return null = 参数不齐（调用方按"无可去皮"处理即可） */
    public static Job job(String targetId, Item target, List<Item> sources, int amount) {
        if (targetId == null || target == null || sources == null || sources.isEmpty() || amount <= 0) return null;
        return new Job(targetId, target, sources, amount);
    }

    // ==================== 一手推进 ====================

    /** 本手收手的原因。{@link #NONE} = 还能续（批次上限到了或任务已补齐）。 */
    public enum Halt {
        NONE, NO_SOURCE, SRC_LOCKED, NO_AXE, NO_SPACE, LIMIT, DEADLINE, DEFER
    }

    /**
     * @param units     完成交付的件数（离流抵账数，含进输出箱/挂账的）
     * @param credited  其中真实进随身存放处、计入投料账本的件数
     * @param consumed  真实离开箱子的原料件数
     * @param axeBroken 本手里断掉的斧子把数
     */
    public record Outcome(Halt halt, int units, int credited, int consumed, int axeBroken) {}

    /**
     * 推进一手（宿主每 tick 对当前品种至多调一次）。
     * 一次至多 {@link SR#STRIP_MAX_PER_TICK} 件，并且受 {@link SR#STRIP_TICK_BUDGET_NS} 时间闸门 ——
     * 绝不因为搬运上限是 512 就逐件跑 512 轮完整转换。
     */
    public static Outcome step(GhostCraftEngine.Host host, Job job) {
        int units = 0, credited = 0, consumed = 0, broken = 0;
        Halt halt = Halt.NONE;
        long t0 = System.nanoTime();
        ServerPlayer sp = host.player();
        ChestIndex idx = host.index();

        while (units < SR.STRIP_MAX_PER_TICK) {
            if (job.remaining <= 0) break;
            long dl = host.deadlineMs();
            if (dl > 0 && System.currentTimeMillis() > dl) { halt = Halt.DEADLINE; break; }
            if (!host.hasSessionRoom()) { halt = Halt.LIMIT; break; }
            if (units > 0 && System.nanoTime() - t0 > SR.STRIP_TICK_BUDGET_NS) break;   // halt 保持 NONE：排尾续

            // ① 选来源（固定顺序；跳过已判无货/已拒提取的）
            Item src = null;
            for (Item cand : job.sources) {
                if (cand == null || job.locked.contains(cand)) continue;
                int avail = idx.count(cand) - Math.max(0, host.reservedCount(cand));
                if (avail <= 0 && !job.swept.contains(cand)) {
                    // 缓存报缺 ≠ 世界没货：物理复扫一次（r22 铁律的搬运版，这里限去皮来源）
                    job.swept.add(cand);
                    int live = idx.sweepRecount(cand, SR.PHASE_A_SWEEP_SLOTS);
                    avail = live - Math.max(0, host.reservedCount(cand));
                }
                if (avail > 0) { src = cand; break; }
            }
            if (src == null) {
                halt = job.locked.isEmpty() ? Halt.NO_SOURCE : Halt.SRC_LOCKED;
                break;
            }

            // ② 选斧子（每件重选：上一件可能把某把用断了，或者断后刚好换到保护组）
            AxeSel axe = pickAxe(sp);
            if (axe == null) { halt = Halt.NO_AXE; break; }

            // ③ 模拟取 1 件原料
            int keep = Math.max(0, host.reservedCount(src));
            ChestIndex.Grab sim = idx.take(src, 1, keep, true, SR.MAX_LOCS_PER_TICK);
            if (sim.taken <= 0) {
                if (sim.outOfBudget) { halt = Halt.DEFER; break; }
                // 缓存说有、模拟掏不出：只读格口/拒提取 → 该来源拉黑，本轮换下一个来源再试
                job.locked.add(src);
                GhostDebug.line("      " + job.targetId + "：来源 " + name(src) + " 箱里有缓存件数但容器拒提取"
                        + "，本任务内跳过这一来源（与去皮映射无关，是那个存储格口的毛病）");
                continue;
            }

            // ④ 模拟落处：一件都没有就不许动原料（对齐阶段 A 搬运的 NO_SPACE 闸门）
            ItemStack probeStack = new ItemStack(job.target);
            StorageTargets.Target dstSim = StorageTargets.find(sp, probeStack, "去皮SIM");
            if (dstSim == null) {
                halt = Halt.NO_SPACE;
                GhostDebug.line("      " + job.targetId + "：存放处（手持/饰品/潜影盒/背包）已满，"
                        + "去皮就此收手，剩余 " + job.remaining + " 件照实记账（原料一件没动）");
                break;
            }

            // ⑤ 真实取 1 件
            ChestIndex.Grab real = idx.take(src, 1, keep, false, SR.MAX_LOCS_PER_TICK);
            if (real.taken <= 0) { halt = Halt.DEFER; break; }        // 同一 tick 内箱被改动：本手改期（封顶由宿主数）
            ItemStack log = real.stacks.get(0);
            consumed += log.getCount();
            host.onConsumed(log);                                      // 耗料账：与幽灵合成同口径

            // ⑥⑦ 保护网：从这里起原料已经真实离开箱子。任何未预见的异常（模组存放处
            // handler 炸、事件监听器炸……）都必须把这 1 件原料交宿主挂账 —— limbo 路径
            // 会话收尾还会再安置，绝不随异常栈蒸发。宁可这一件"白回原料、不抵缺口"，
            // 不可黑料；缺口抵账只发生在交付成功之后（units/remaining 都在 try 里才动）。
            try {
                // ⑥ 扣耐久（原版链路；破碎与清槽全由 hurtAndBreak 自己收尾，本引擎不碰槽位）
                int before = axe.stack.isDamageableItem() ? axe.stack.getDamageValue() : -1;
                final boolean[] broke = {false};
                try {
                    axe.stack.hurtAndBreak(1, sp.serverLevel(), sp, item -> broke[0] = true);
                } catch (Throwable t) {
                    // 模组的 damageItem 钩子炸了：原料已耗，产物照常交付 —— 黑的是耐久账，不黑料不黑斧
                    GhostDebug.throwAt("去皮扣耐久(" + name(axe.stack.getItem()) + ")", t);
                    GhostDebug.detail("斧子耐久钩子抛异常，本件去皮照常交付、未确认扣点：" + t.getClass().getSimpleName());
                }
                if (broke[0] || axe.stack.isEmpty()) {
                    broken++;
                    try {
                        sp.level().playSound(null, sp.blockPosition(), SoundEvents.ITEM_BREAK,
                                SoundSource.PLAYERS, 1.0F, 1.0F);
                    } catch (Throwable ignored) {}
                    GhostDebug.line("      幽灵去皮：斧子用断（" + name(axe.stack.getItem())
                            + "）—— 破碎清槽由原版 hurtAndBreak 内部完成，引擎未额外改动槽位；下一件自动换下把");
                } else if (!axe.breakable && before >= 0) {
                    int rem = axe.stack.getMaxDamage() - axe.stack.getDamageValue();
                    if (rem < SR.STRIP_PROTECT_MIN_REMAIN) {
                        GhostDebug.detail("保护组斧实际损耗超出预扣（模组 damageItem 自己扣了多点），"
                                + name(axe.stack.getItem()) + " 现剩 " + rem + " 点");
                    }
                }

                // ⑦ 交付 1 件（随身 → 输出箱 → 挂账；投料账本只认随身段）
                int got = deliverOne(host, new ItemStack(job.target));
                units++;
                credited += got;
                job.remaining--;               // closed 口径：离开去皮流程即抵缺口（与合成引擎一致）

                if (!job.firstLinePrinted) {
                    job.firstLinePrinted = true;
                    GhostDebug.line("      幽灵去皮第一件[" + job.targetId + "]：来源 " + name(src)
                            + "，媒介 " + name(axe.stack.getItem())
                            + (axe.breakable ? "（允许损耗至损坏组）" : "（保护组，选定时剩余 " + axe.remaining + " 点）"));
                }
            } catch (Throwable t) {
                GhostDebug.throwAt("去皮单件流程(" + job.targetId + ")", t);
                host.stash(log.copy());
                GhostDebug.line("      去皮单件流程异常：已到手的 1 件原料交宿主挂账（不落地、不黑料），"
                        + "本件不计抵账，剩余 " + job.remaining + " 件排队尾由上限封顶");
                halt = Halt.DEFER;
                break;
            }
        }

        if (units > 0 || GhostDebug.on()) {
            GhostDebug.line("      去皮一手[" + job.targetId + "]：交付 " + units + " 件（计账 " + credited
                    + "），耗原料 " + consumed + " 件，断斧 " + broken + " 把，还差 " + job.remaining
                    + " 件，收手原因 " + halt.name());
        }
        return new Outcome(halt, units, credited, consumed, broken);
    }

    // ==================== 交付（三段式，全程不落地） ====================

    /** @return 进随身存放处的件数（投料账本口径） */
    private static int deliverOne(GhostCraftEngine.Host host, ItemStack out) {
        int credited = 0;
        ItemStack pending = out;
        StorageTargets.Target dst = StorageTargets.find(host.player(), pending, "去皮COMMIT");
        if (dst != null) {
            ItemStack left = StorageTargets.commit(dst, pending);
            int got = pending.getCount() - left.getCount();
            if (got > 0) {
                host.onPlaced(pending.copyWithCount(got));
                credited += got;
            }
            pending = left;
        }
        if (!pending.isEmpty()) {
            insertIntoOutputs(host, pending, "去皮缺口件（背包已满）");
        }
        if (!pending.isEmpty()) {
            int n = pending.getCount();
            ItemStack snap = pending.copyWithCount(n);
            host.stash(pending);
            host.noteOverflow(snap, "limbo");
        }
        return credited;
    }

    /** 输出箱只进不出：与 {@code GhostCraftEngine.insertIntoOutputs} 同实现同口径。 */
    private static int insertIntoOutputs(GhostCraftEngine.Host host, ItemStack st, String why) {
        if (st == null || st.isEmpty()) return 0;
        List<net.minecraft.core.BlockPos> outs = host.outputs();
        if (outs == null || outs.isEmpty()) return 0;
        int put = 0;
        for (net.minecraft.core.BlockPos pos : outs) {
            if (st.isEmpty()) break;
            net.neoforged.neoforge.items.IItemHandler h = host.outputAt(pos);
            if (h == null) continue;
            ItemStack left = net.neoforged.neoforge.items.ItemHandlerHelper
                    .insertItem(h, st.copy(), false);
            int got = st.getCount() - left.getCount();
            if (got > 0) {
                put += got;
                st.shrink(got);
                host.noteOverflow(st.copyWithCount(got), "output");
            }
        }
        return put;
    }

    // ==================== 斧子选择 ====================

    /** 一次确定性选择的结果：live 栈引用 + 槽位信息（纯日志用）+ 分组与剩余耐久。 */
    static final class AxeSel {
        final ItemStack stack;       // 玩家槽位里的活引用（hurtAndBreak 直接结算在这上面）
        final int slot;              // 主物品栏下标；-1 = 副手
        final boolean offhand;
        final boolean breakable;     // true = 原版四种（允许损耗至损坏）；false = 保护组
        final int remaining;

        AxeSel(ItemStack stack, int slot, boolean offhand, boolean breakable, int remaining) {
            this.stack = stack;
            this.slot = slot;
            this.offhand = offhand;
            this.breakable = breakable;
            this.remaining = remaining;
        }
    }

    /**
     * 确定性选斧：分组 → 剩余耐久升序 → 槽位扫描顺序。每件重选，成本是一次 37 格扫描。
     */
    static AxeSel pickAxe(ServerPlayer sp) {
        Inventory inv;
        try {
            inv = sp.getInventory();
        } catch (Throwable t) {
            return null;
        }
        if (inv == null || inv.items == null) return null;
        AxeSel best = null;
        int n = Math.min(36, inv.items.size());
        for (int i = 9; i < n; i++) best = better(best, consider(inv.items.get(i), i, false));
        for (int i = 0; i < Math.min(9, n); i++) best = better(best, consider(inv.items.get(i), i, false));
        ItemStack off = (inv.offhand != null && !inv.offhand.isEmpty()) ? inv.offhand.get(0) : ItemStack.EMPTY;
        best = better(best, consider(off, -1, true));
        return best;
    }

    private static AxeSel consider(ItemStack st, int slot, boolean offhand) {
        if (st == null || st.isEmpty()) return null;
        try {
            // 能力声明是唯一门槛：不用 instanceof AxeItem 兜底，明确拒绝去皮的工具不会被继承关系带进来
            if (!st.canPerformAction(ItemAbilities.AXE_STRIP)) return null;
            boolean g1 = st.is(Items.WOODEN_AXE) || st.is(Items.STONE_AXE)
                    || st.is(Items.IRON_AXE) || st.is(Items.GOLDEN_AXE);
            int max = st.getMaxDamage();
            int rem = st.isDamageableItem() ? max - st.getDamageValue() : 0;
            if (!g1) {
                if (!st.isDamageableItem() || max <= 0) return null;
                if (rem <= SR.STRIP_PROTECT_MIN_REMAIN) return null;   // 最坏再扣 1 点也必须 ≥ 50
            }
            return new AxeSel(st, slot, offhand, g1, rem);
        } catch (Throwable t) {
            GhostDebug.throwAt("去皮斧子判定", t);
            return null;
        }
    }

    /** a 是已选中的更好人选：先按分组，再按剩余耐久升序，平手保先扫到的（调用方按固定顺序喂）。 */
    private static AxeSel better(AxeSel a, AxeSel b) {
        if (b == null) return a;
        if (a == null) return b;
        if (a.breakable != b.breakable) return a.breakable ? a : b;
        if (a.remaining != b.remaining) return a.remaining < b.remaining ? a : b;
        return a;
    }

    private static String name(Item it) {
        try {
            return BuiltInRegistries.ITEM.getKey(it).toString();
        } catch (Throwable t) {
            return "?";
        }
    }
}
