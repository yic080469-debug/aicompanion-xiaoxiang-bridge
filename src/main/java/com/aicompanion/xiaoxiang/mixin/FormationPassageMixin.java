package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.block.formation.ActiveDomeIndex;
import com.xiaoxiang.cultivation.block.formation.FormationPassage;
import com.xiaoxiang.cultivation.cultivation.sect.SectSavedData;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = FormationPassage.class, remap = false)
public abstract class FormationPassageMixin {
    @Inject(method = "permits", at = @At("RETURN"), cancellable = true)
    private static void xx$allowOwnedCompanionPassage(
            ServerLevel level,
            ActiveDomeIndex.Dome dome,
            Entity entity,
            CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue()) || level == null || dome == null) {
            return;
        }
        if (!(entity instanceof CompanionAgent companion)) {
            return;
        }
        UUID ownerId = companion.ownerId();
        if (ownerId == null) {
            return;
        }
        if (ownerId.equals(dome.owner())) {
            cir.setReturnValue(true);
            return;
        }
        if (!dome.sect().isEmpty() && SectSavedData.get(level).isRegisteredMemberOfSect(dome.sect(), ownerId)) {
            cir.setReturnValue(true);
        }
    }
}
