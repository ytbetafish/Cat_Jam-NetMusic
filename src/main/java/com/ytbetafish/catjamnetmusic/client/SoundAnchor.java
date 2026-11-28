package com.ytbetafish.catjamnetmusic.client;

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
 * <p>网络音乐机的四个客户端声音类虽然各自不同，但都有一个能用的锚点字段：</p>
 * <ul>
 *   <li>{@code NetMusicSound} / {@code BigMegaphoneSound} → {@code BlockPos pos}</li>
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

    public static SoundAnchor of(SoundInstance sound) {        Accessor accessor = ACCESSORS.computeIfAbsent(sound.getClass(), Accessor::scan);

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

    /** 直接拿一个方块坐标当锚点（大喇叭在没有声音实例时也要有落脚点）。 */
    public static SoundAnchor ofBlockPos(BlockPos pos) {
        return pos == null ? null : new SoundAnchor(pos, -1);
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
        static Accessor scan(Class<?> type) {
            Field blockPosField = null;
            Field entityField = null;

            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    if (blockPosField == null && field.getType() == BlockPos.class) {
                        blockPosField = accessible(field);
                    } else if (entityField == null && Entity.class.isAssignableFrom(field.getType())) {
                        entityField = accessible(field);
                    }
                }
                if (blockPosField != null && entityField != null) {
                    break;
                }
            }

            return new Accessor(blockPosField, entityField);
        }

        private static Field accessible(Field field) {
            try {
                field.setAccessible(true);
                return field;
            } catch (RuntimeException e) {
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
                return null;
            }
        }
    }
}
