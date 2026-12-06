package com.ytbetafish.catjamnetmusic.client;

import com.ytbetafish.catjamnetmusic.CatJamNetMusic;
import com.ytbetafish.catjamnetmusic.Config;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一个「正在响的音乐挂在谁身上」的锚点。
 *
 * <p>网络音乐机的几个客户端声音类虽然各自不同，但都有一个能用的锚点字段：</p>
 * <ul>
 *   <li>{@code NetMusicSound} → {@code BlockPos pos}</li>
 *   <li>{@code MaidNetMusicSound} → {@code EntityMaid maid}</li>
 *   <li>{@code NetMusicBackpackSound} → {@code Entity entity}</li>
 * </ul>
 *
 * <p>与其给每个类写一个 mixin，不如按字段类型扫一遍——以后网络音乐机再加新的播放器，
 * 只要它持有一个 {@code BlockPos} 或 {@code Entity} 字段，这里就自动认识。</p>
 */
public final class SoundAnchor {
    private static final Map<Class<?>, Accessor> ACCESSORS = new ConcurrentHashMap<>();

    private final BlockPos blockPos;
    private final int entityId;

    private SoundAnchor(BlockPos blockPos, int entityId) {
        this.blockPos = blockPos;
        this.entityId = entityId;
    }

    public static SoundAnchor of(SoundInstance sound) {
        Accessor accessor = ACCESSORS.computeIfAbsent(sound.getClass(), Accessor::scan);

        // 实体优先：便携式播放器、女仆背包这类声音是「跟着谁走」的，
        // 它们身上往往同时挂着玩家/女仆和某个方块坐标，方块坐标只是发声原点，
        // 跟着人走才是玩家看到的效果。只有拿不到活着的实体时才退回方块。
        Entity entity = accessor.readEntity(sound);
        if (entity != null && entity.isAlive()) {
            return new SoundAnchor(null, entity.getId());
        }

        BlockPos pos = accessor.readBlockPos(sound);
        if (pos != null) {
            return new SoundAnchor(pos, -1);
        }
        return null;
    }

    public boolean isEntity() {
        return this.entityId >= 0;
    }

    public BlockPos blockPos() {
        return this.blockPos;
    }

    public int entityId() {
        return this.entityId;
    }

    /**
     * 反射结果按类缓存。没有任何锚点字段的类也会缓存成空 Accessor，避免每次 play 都重扫。
     */
    private record Accessor(Field blockPosField, Field entityField) {
        /** 字段名里出现这些词，更可能真的是「播放位置」而不是同名字段里的装饰性数据。 */
        private static final String[] BLOCK_HINTS = {"pos", "position", "block", "origin"};
        private static final String[] ENTITY_HINTS = {"player", "maid", "owner", "entity", "entityid"};

        static Accessor scan(Class<?> type) {
            Field bestBlock = null;
            int bestBlockScore = -1;
            Field bestEntity = null;
            int bestEntityScore = -1;

            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    if (field.getType() == BlockPos.class) {
                        int score = score(field, BLOCK_HINTS);
                        if (score > bestBlockScore) {
                            Field accessible = accessible(field, type);
                            if (accessible != null) {
                                bestBlock = accessible;
                                bestBlockScore = score;
                            }
                        }
                    } else if (Entity.class.isAssignableFrom(field.getType())) {
                        int score = score(field, ENTITY_HINTS);
                        if (score > bestEntityScore) {
                            Field accessible = accessible(field, type);
                            if (accessible != null) {
                                bestEntity = accessible;
                                bestEntityScore = score;
                            }
                        }
                    }
                }
            }

            if (Config.current().debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] anchor scan {}: block={} (score {}), entity={} (score {})",
                        type.getSimpleName(),
                        bestBlock == null ? "-" : bestBlock.getName(), bestBlockScore,
                        bestEntity == null ? "-" : bestEntity.getName(), bestEntityScore);
            }
            return new Accessor(bestBlock, bestEntity);
        }

        /**
         * 字段名与提示词的吻合度：完全等于某个提示词得 3 分，包含得 2 分，无关字段 0 分。
         * 同一类型有多个字段时，靠分数差挑；分数相同时按声明顺序取前者，并在调试日志里能看到。
         */
        private static int score(Field field, String[] hints) {
            String name = field.getName().toLowerCase(java.util.Locale.ROOT);
            for (String hint : hints) {
                if (name.equals(hint)) {
                    return 3;
                }
            }
            for (String hint : hints) {
                if (name.contains(hint)) {
                    return 2;
                }
            }
            return 0;
        }

        private static Field accessible(Field field, Class<?> owner) {
            try {
                field.setAccessible(true);
                return field;
            } catch (RuntimeException e) {
                CatJamNetMusic.LOGGER.warn("[catjam_netmusic] cannot access {}.{}: {}",
                        owner.getSimpleName(), field.getName(), e.toString());
                return null;
            }
        }

        BlockPos readBlockPos(SoundInstance sound) {
            if (this.blockPosField == null) {
                return null;
            }
            try {
                Object value = this.blockPosField.get(sound);
                return value instanceof BlockPos pos ? pos : null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                warnReadFailure("BlockPos", sound, e);
                return null;
            }
        }

        Entity readEntity(SoundInstance sound) {
            if (this.entityField == null) {
                return null;
            }
            try {
                Object value = this.entityField.get(sound);
                return value instanceof Entity entity ? entity : null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                warnReadFailure("Entity", sound, e);
                return null;
            }
        }

        private void warnReadFailure(String kind, SoundInstance sound, Exception e) {
            CatJamNetMusic.LOGGER.warn("[catjam_netmusic] reading {} field from {} failed: {}",
                    kind, sound.getClass().getName(), e.toString());
        }
    }
}
