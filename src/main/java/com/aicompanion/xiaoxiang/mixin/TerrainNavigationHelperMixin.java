package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.xiaoxiang.bridge.ProtectedBlockStore;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ensures TerrainNavigationHelper's unstuck soft-obstruction clearing never breaks
 * user-protected blocks (e.g., amethyst base floors) or cultivation facilities.
 */
@Mixin(targets = "com.aicompanion.entity.TerrainNavigationHelper", remap = false)
public abstract class TerrainNavigationHelperMixin {
    @Inject(
            method = "isProtectedBlock(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z",
            at = @At("HEAD"),
            cancellable = true)
    private static void xx$respectProtectedBlocks(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            CallbackInfoReturnable<Boolean> cir) {
        if (ProtectedBlockStore.isProtected(state, pos, level)) {
            cir.setReturnValue(true);
        }
    }
}
