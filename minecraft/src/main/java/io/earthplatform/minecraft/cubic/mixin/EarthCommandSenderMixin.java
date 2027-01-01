package io.earthplatform.minecraft.cubic.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Who sent a command, whoever it runs as. NeoForge opens the field and Fabric does not. */
@Mixin(CommandSourceStack.class)
public interface EarthCommandSenderMixin {
    @Accessor("source") CommandSource earthplatform$sender();
}
