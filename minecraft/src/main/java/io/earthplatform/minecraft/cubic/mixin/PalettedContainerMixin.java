package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.PalettedContainerDeepCopy;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.IdMap;
import net.minecraft.util.BitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Fast deep copy for {@link PalettedContainer} that binds a fresh palette with {@code resizeHandler = copy}. */
@Mixin(PalettedContainer.class)
abstract class PalettedContainerMixin<T> implements PalettedContainerDeepCopy.ContainerHook<T> {
    @Shadow @Final private IdMap<T> registry;
    @Shadow @Final private PalettedContainer.Strategy strategy;
    @Unique private static volatile PalettedContainerDeepCopy.Handles earthplatform$handles;

    @Unique
    private static PalettedContainerDeepCopy.Handles earthplatform$resolveHandles() {
        PalettedContainerDeepCopy.Handles handles = earthplatform$handles;
        if (handles == null) {
            handles = PalettedContainerDeepCopy.Handles.resolve(MethodHandles.lookup());
            earthplatform$handles = handles;
        }
        return handles;
    }

    @Override
    @SuppressWarnings("unchecked")
    public PalettedContainer<T> earthplatform$deepCopy() {
        PalettedContainerDeepCopy.Handles h = earthplatform$resolveHandles();
        try {
            Object data = h.dataGetter.invokeExact((Object) this);
            BitStorage storage = (BitStorage) h.storageGetter.invokeExact(data);
            Palette<T> palette = (Palette<T>) (Palette<?>) h.paletteGetter.invokeExact(data);
            if (storage instanceof ZeroBitStorage) {
                return new PalettedContainer<>(registry, palette.valueFor(0), strategy);
            }
            List<T> values;
            if (palette instanceof GlobalPalette<?>) {
                values = List.of();
            } else {
                int size = palette.getSize();
                ArrayList<T> list = new ArrayList<>(size);
                for (int i = 0; i < size; i++) list.add(palette.valueFor(i));
                values = list;
            }
            Object config = h.configGetter.invokeExact(data);
            return (PalettedContainer<T>) h.fiveArgCtor.invokeExact(registry, strategy, config, storage.copy(), (List<?>) values);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("PalettedContainer fast deep copy failed", failure);
        }
    }
}
