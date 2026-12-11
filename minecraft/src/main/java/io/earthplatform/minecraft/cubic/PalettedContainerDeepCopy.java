package io.earthplatform.minecraft.cubic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import net.minecraft.core.IdMap;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Shared non-mixin helpers for fast {@link PalettedContainer} deep copying with an independent
 * {@code PaletteResize} bound to the new copy (including third-party palettes such as Lithium's).
 */
public final class PalettedContainerDeepCopy {
    private PalettedContainerDeepCopy() {}

    /** Implemented by {@link PalettedContainer} via {@code PalettedContainerMixin}. */
    public interface ContainerHook<T> {
        PalettedContainer<T> earthplatform$deepCopy();
    }

    /** Resolved {@link MethodHandle} accessors for {@link PalettedContainer}'s nest-private {@code Data} record and 5-arg constructor. */
    public static final class Handles {
        public final MethodHandle dataGetter;
        public final MethodHandle configGetter;
        public final MethodHandle storageGetter;
        public final MethodHandle paletteGetter;
        public final MethodHandle fiveArgCtor;

        private Handles(MethodHandle dataGetter, MethodHandle configGetter, MethodHandle storageGetter,
                        MethodHandle paletteGetter, MethodHandle fiveArgCtor) {
            this.dataGetter = dataGetter;
            this.configGetter = configGetter;
            this.storageGetter = storageGetter;
            this.paletteGetter = paletteGetter;
            this.fiveArgCtor = fiveArgCtor;
        }

        /** Resolves all handles using a {@link MethodHandles.Lookup} created inside {@link PalettedContainer}. */
        public static Handles resolve(MethodHandles.Lookup lookup) {
            try {
                Field dataField = null;
                for (Field field : PalettedContainer.class.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    Class<?> type = field.getType();
                    if (type.isRecord() && type.getEnclosingClass() == PalettedContainer.class
                            && hasFieldOfType(type, BitStorage.class) && hasFieldOfType(type, Palette.class)) {
                        dataField = field;
                        break;
                    }
                }
                if (dataField == null) throw new IllegalStateException("PalettedContainer.data field not found");

                Class<?> dataClass = dataField.getType();
                Field storageField = null, paletteField = null, configField = null;
                for (Field field : dataClass.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    Class<?> type = field.getType();
                    if (type == BitStorage.class) storageField = field;
                    else if (type == Palette.class) paletteField = field;
                    else if (type.isRecord() && type.getEnclosingClass() == PalettedContainer.class) configField = field;
                }
                if (storageField == null || paletteField == null || configField == null) {
                    throw new IllegalStateException("PalettedContainer$Data fields incomplete");
                }

                Constructor<?> ctor = PalettedContainer.class.getDeclaredConstructor(
                        IdMap.class, PalettedContainer.Strategy.class, configField.getType(), BitStorage.class, List.class);

                MethodHandle dataGetter = lookup.unreflectGetter(dataField)
                        .asType(MethodType.methodType(Object.class, Object.class));
                MethodHandle configGetter = lookup.unreflectGetter(configField)
                        .asType(MethodType.methodType(Object.class, Object.class));
                MethodHandle storageGetter = lookup.unreflectGetter(storageField)
                        .asType(MethodType.methodType(BitStorage.class, Object.class));
                MethodHandle paletteGetter = lookup.unreflectGetter(paletteField)
                        .asType(MethodType.methodType(Palette.class, Object.class));
                MethodHandle fiveArgCtor = lookup.unreflectConstructor(ctor)
                        .asType(MethodType.methodType(PalettedContainer.class,
                                IdMap.class, PalettedContainer.Strategy.class, Object.class, BitStorage.class, List.class));
                return new Handles(dataGetter, configGetter, storageGetter, paletteGetter, fiveArgCtor);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Could not resolve PalettedContainer deep-copy handles", failure);
            }
        }

        private static boolean hasFieldOfType(Class<?> owner, Class<?> wanted) {
            for (Field field : owner.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == wanted) return true;
            }
            return false;
        }
    }
}
