package com.ytbetafish.catjamnetmusic.client;

import net.minecraft.core.BlockPos;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 只读地看一眼网络音乐机客户端「哪些大喇叭还在广播」。
 *
 * <p>大喇叭的音源不能只靠「有没有声音实例」来判断：在界面里换台时，客户端会先收到
 * Stop（旧 session）再收到 Start（新 session），中间还有 HLS 重连、打开失败重试，
 * 声音可能整整几秒不存在，甚至一次都没被 {@code SoundEngine.play} 起来。这时候猫就
 * 没音源了。所以直接问 NetMusic 自己：它的 {@code TRACKED_BROADCASTS} 里还有哪些广播。</p>
 *
 * <p>类不在（没装大喇叭 / 换了实现）就返回空表，一切照旧走声音实例那条路。</p>
 */
final class MegaphoneProbe {
    private static final String MANAGER = "com.github.tartaricacid.netmusic.client.audio.BigMegaphoneClientManager";
    private static boolean resolved;
    private static Map<?, ?> trackedBroadcasts;
    private static Field posField;
    private static Field rangeField;

    private MegaphoneProbe() {
    }

    /** 一条正在广播的大喇叭：坐标 + 广播范围（格）。 */
    record Entry(BlockPos pos, int range) {
    }

    /** 当前客户端登记着的全部广播。读不出来就是空表。 */
    static List<Entry> entries() {
        Map<?, ?> broadcasts = broadcasts();
        if (broadcasts == null || broadcasts.isEmpty()) {
            return List.of();
        }
        List<Entry> result = new ArrayList<>(broadcasts.size());
        try {
            for (Object tracked : broadcasts.values()) {
                if (tracked == null) {
                    continue;
                }
                BlockPos pos = (BlockPos) posField.get(tracked);
                if (pos == null) {
                    continue;
                }
                Object range = rangeField.get(tracked);
                int rangeValue = range instanceof Integer value ? value : 0;
                result.add(new Entry(pos, rangeValue));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return List.of();
        }
        return result;
    }

    /** 这个位置上是否还登记着一条广播。 */
    static boolean isBroadcasting(BlockPos pos) {
        Map<?, ?> broadcasts = broadcasts();
        if (broadcasts == null || pos == null) {
            return false;
        }
        try {
            return broadcasts.containsKey(pos.asLong());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Map<?, ?> broadcasts() {
        if (resolved) {
            return trackedBroadcasts;
        }
        resolved = true;
        try {
            Class<?> managerClass = Class.forName(MANAGER);
            Field field = managerClass.getDeclaredField("TRACKED_BROADCASTS");
            field.setAccessible(true);
            Object value = field.get(null);
            if (value instanceof Map<?, ?> map) {
                trackedBroadcasts = map;
            }
            Class<?> trackedClass = Class.forName(MANAGER + "$TrackedBroadcast");
            posField = trackedClass.getDeclaredField("pos");
            posField.setAccessible(true);
            rangeField = trackedClass.getDeclaredField("range");
            rangeField.setAccessible(true);
        } catch (Throwable ignored) {
            // 没装大喇叭，或者 NetMusic 以后改了字段名：这条路就当不存在。
            trackedBroadcasts = null;
            posField = null;
            rangeField = null;
        }
        return trackedBroadcasts;
    }
}
