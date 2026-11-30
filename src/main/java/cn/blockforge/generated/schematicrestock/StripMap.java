package cn.blockforge.generated.schematicrestock;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * <b>幽灵去皮（1.1.0 新增）的反查表</b>：目标「去皮物品」→ 可用的「未去皮来源物品」清单。
 *
 * <h3>表从哪儿来 —— 以实际映射为准，不做字符串推导</h3>
 * <p>1.21.1 NeoForge 的斧子去皮有两条注册通道：原版 {@code AxeItem.STRIPPABLES}（树皮方块 →
 * 去皮方块的一对一表，含原木/木头/菌柄/菌核全家），以及数据包/模组用的数据映射
 * {@code neoforge:strippables}（{@link net.neoforged.neoforge.registries.datamaps.builtin.NeoForgeDataMaps#STRIPPABLES}）。
 * 两条路最终都汇进公开静态方法 {@link AxeItem#getAxeStrippingState(BlockState)} ——
 * 字节码核实（neoforge 21.1.244）：它先查数据映射（命中则 {@code Strippable.strippedBlock()} +
 * {@code withPropertiesOf} 保留轴向），再查原版表（补上 {@code RotatedPillarBlock.AXIS}）。
 * <b>游戏内右键去皮走的就是这一张表</b>。</p>
 *
 * <p>所以本表不硬编码任何木种、不做 {@code *_log → stripped_*_log} 的字符串替换：
 * 直接遍历方块注册表，把每个方块喂给 {@code getAxeStrippingState}，凡返回了不同方块的，
 * 就登记一条「去皮方块的物品 ← 树皮方块的物品」。模组往数据映射里加的额外去皮对
 * 会自动被收进来（前提：它走的就是这条右键通道 —— 靠自己重写 {@code useOn} 实现"去皮"的
 * 特殊方块不在本表覆盖范围，见 README 的兼容说明）。</p>
 *
 * <h3>时效与确定性</h3>
 * <p>数据映射随数据包热更，方块注册表在启动后冻结 —— 折中方案：<b>每个补料会话开始时
 * 重建一次</b>（一次纯内存遍历，几千个方块、亚毫秒级），会话内不再变。
 * 一个目标若有多个来源方块（个别整合包的合并映射），来源清单按注册表 id 排序固定，
 * 同一状态下选择结果可复现。</p>
 */
public final class StripMap {

    /** 目标（去皮物品）→ 来源（未去皮物品）清单；构建完成后整体替换，读方无需加锁。 */
    private static volatile Map<Item, List<Item>> current = Map.of();
    /** 是否已经构建过（区别于"构建过但结果为空"——空表也可能是真实现，比如极瘦的数据包）。 */
    private static volatile boolean built;

    private StripMap() {}

    /**
     * 重建反查表并缓存。服务端主线程调用（会话开始时一次）。
     * 任何单个方块解析失败只跳过这一条，不影响整张表 —— 表缺一条的后果只是该品种走回原路径。
     */
    public static Map<Item, List<Item>> rebuild() {
        long t0 = System.nanoTime();
        Map<Item, LinkedHashSet<Item>> raw = new HashMap<>();
        int pairs = 0;
        try {
            for (Block bark : BuiltInRegistries.BLOCK) {
                if (bark == null) continue;
                try {
                    BlockState bs = bark.defaultBlockState();
                    if (bs.isAir()) continue;
                    BlockState stripped = AxeItem.getAxeStrippingState(bs);
                    if (stripped == null || stripped.isAir()) continue;
                    Block target = stripped.getBlock();
                    if (target == null || target == bark) continue;
                    Item src = blockItem(bark);
                    Item dst = blockItem(target);
                    if (src == null || dst == null) continue;
                    if (raw.computeIfAbsent(dst, k -> new LinkedHashSet<>(2)).add(src)) pairs++;
                } catch (Throwable perBlock) {
                    // 个别模组的方块 defaultBlockState/getAxeStrippingState 抛异常：跳过这一对，绝不打断整表
                    GhostDebug.detail("去皮映射扫描跳过方块 " + BuiltInRegistries.BLOCK.getKey(bark)
                            + "：" + perBlock.getClass().getSimpleName());
                }
            }
        } catch (Throwable t) {
            GhostDebug.throwAt("去皮映射表构建", t);
            current = Map.of();
            built = true;
            return current;
        }
        Map<Item, List<Item>> fixed = new HashMap<>(raw.size());
        List<Item> keys = new ArrayList<>(raw.keySet());
        keys.sort(Comparator.comparing(i -> String.valueOf(BuiltInRegistries.ITEM.getKey(i))));
        for (Item dst : keys) {
            List<Item> srcs = new ArrayList<>(raw.get(dst));
            srcs.sort(Comparator.comparing(i -> String.valueOf(BuiltInRegistries.ITEM.getKey(i))));
            fixed.put(dst, List.copyOf(srcs));
        }
        current = Map.copyOf(fixed);
        built = true;
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        GhostDebug.line("══ 去皮映射表（实际映射反查，含 neoforge:strippables 数据映射）："
                + pairs + " 对，覆盖 " + current.size() + " 种去皮目标，构建 " + ms + "ms");
        return current;
    }

    /** 会话里直接用缓存（首次没有缓存时现场构建）。 */
    public static Map<Item, List<Item>> ensure() {
        Map<Item, List<Item>> m = current;
        if (!built) m = rebuild();
        return m;
    }

    /**
     * 方块的"本体物品"：只认与该方块严格对应的 {@link BlockItem}。
     * {@code asItem()} 返回 AIR、不是 BlockItem、或这个 BlockItem 对应的其实是别的方块
     * （个别模组的别名注册）→ 判"解析不出物品"，返回 null，调用方安全跳过。
     */
    private static Item blockItem(Block b) {
        Item it = b.asItem();
        if (it == null || it == Items.AIR) return null;
        if (!(it instanceof BlockItem bi)) return null;
        if (bi.getBlock() != b) return null;
        return it;
    }
}
