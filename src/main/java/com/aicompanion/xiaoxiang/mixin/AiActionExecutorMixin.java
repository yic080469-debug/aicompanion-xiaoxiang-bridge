package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiActionExecutor;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.util.AiLocale;
import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.aicompanion.xiaoxiang.bridge.ProtectedBlockStore;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangActionHandler;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangCombatTactics;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangGoalPlanner;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangSmartCraftService;
import java.util.Locale;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AiActionExecutor.class, remap = false)
public abstract class AiActionExecutorMixin {
    @Shadow
    private CompanionAgent companion;

    @Shadow
    private AiActionCommand action;

    @Shadow
    private int actionAge;

    @Shadow
    private LivingEntity enemy;

    @Shadow
    private BlockPos miningPosition;

    @Shadow
    private BlockPos exploreMinePos;

    @Shadow
    private Set<BlockPos> skippedMineTargets;

    @Shadow
    private static boolean canWorkAt(ServerLevel level, ServerPlayer owner, BlockPos position) {
        throw new AssertionError();
    }

    @Shadow
    private void finish() {
        throw new AssertionError();
    }

    @Shadow
    private void clearMiningTarget() {
        throw new AssertionError();
    }

    @Shadow
    private void resetMiningProgress() {
        throw new AssertionError();
    }

    @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
    private void xx$handleCultivationInteract(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.action == null || this.action.target() == null || !this.action.target().startsWith("xx:")) {
            return;
        }
        try {
            XiaoxiangActionHandler.tick(this.companion, this.action, this.actionAge, level, owner, this::finish);
        } catch (Throwable error) {
            XiaoxiangActionHandler.handleError(this.companion, error, this::finish);
        }
        ci.cancel();
    }

    @Inject(method = "matchesBlock", at = @At("HEAD"), cancellable = true)
    private void xx$excludeProtectedBlocksFromMatch(BlockState state, CallbackInfoReturnable<Boolean> cir) {
        if (ProtectedBlockStore.isProtected(state, null, null)) {
            cir.setReturnValue(false);
        }
    }

    @Redirect(
            method = {"findMiningTarget", "findTopsoilCoveringStone"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/entity/AiActionExecutor;canWorkAt(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean xx$skipProtectedMiningCandidate(ServerLevel level, ServerPlayer owner, BlockPos pos) {
        if (!canWorkAt(level, owner, pos)) {
            return false;
        }
        return !ProtectedBlockStore.isProtected(level.getBlockState(pos), pos, level);
    }

    @Redirect(
            method = "tryStartExploreActivity",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/entity/AiActionExecutor;canWorkAt(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;)Z",
                    ordinal = 0))
    private boolean xx$skipProtectedExploreOre(ServerLevel level, ServerPlayer owner, BlockPos pos) {
        if (!canWorkAt(level, owner, pos)) {
            return false;
        }
        return !ProtectedBlockStore.isProtected(level.getBlockState(pos), pos, level);
    }

    @Inject(method = "findMiningTarget", at = @At("RETURN"), cancellable = true)
    private void xx$filterProtectedMiningTarget(
            ServerLevel level, ServerPlayer owner, CallbackInfoReturnable<BlockPos> cir) {
        BlockPos found = cir.getReturnValue();
        if (found != null && level != null && ProtectedBlockStore.isProtected(level.getBlockState(found), found, level)) {
            this.skippedMineTargets.add(found.immutable());
            if (found.equals(this.companion.pointedBlockPos())) {
                this.companion.clearPointedBlock();
            }
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "mine", at = @At("HEAD"), cancellable = true)
    private void xx$blockProtectedMining(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.action != null && ProtectedBlockStore.isTargetQueryProtected(this.action.target())) {
            this.clearMiningTarget();
            this.companion.clearPointedBlock();
            this.companion.stopMoving();
            this.companion.setTaskStatusText("");
            this.companion.showSpeechBubble(AiLocale.tr(
                    this.companion.prefersChinese(),
                    "这是受保护的禁挖方块，我不会去挖它！",
                    "That block is on the protected list—I won't mine it!"), 100);
            this.finish();
            ci.cancel();
            return;
        }
        if (this.miningPosition != null && level != null
                && ProtectedBlockStore.isProtected(level.getBlockState(this.miningPosition), this.miningPosition, level)) {
            BlockPos blocked = this.miningPosition.immutable();
            this.skippedMineTargets.add(blocked);
            if (blocked.equals(this.companion.pointedBlockPos())) {
                this.companion.clearPointedBlock();
            }
            this.clearMiningTarget();
            this.companion.stopMoving();
            ci.cancel();
        }
    }

    @Inject(method = "stepExploreMining", at = @At("HEAD"), cancellable = true)
    private void xx$blockProtectedExploreMining(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.exploreMinePos != null && level != null
                && ProtectedBlockStore.isProtected(level.getBlockState(this.exploreMinePos), this.exploreMinePos, level)) {
            this.exploreMinePos = null;
            this.resetMiningProgress();
            this.companion.stopMoving();
            ci.cancel();
        }
    }

    @Inject(method = "craftItem", at = @At("HEAD"), cancellable = true)
    private void xx$smartModdedCraft(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.action == null || this.action.target() == null) {
            return;
        }
        try {
            if (XiaoxiangGoalPlanner.shouldBlockRedundantToolCraft(this.companion, this.action.target())) {
                this.companion.setTaskStatusText("");
                this.finish();
                ci.cancel();
                return;
            }
        } catch (Throwable ignored) {
        }
        String norm = this.action.target().strip().toLowerCase(Locale.ROOT);
        if (norm.isEmpty() || norm.equals("upgrade_tools") || norm.equals("upgrade") || norm.equals("tools")
                || norm.contains("升级工具") || norm.contains("合工具") || norm.contains("做工具")
                || norm.contains("升级装备") || norm.equals("工具")) {
            return;
        }
        try {
            if (XiaoxiangSmartCraftService.trySmartCraft(
                    this.companion, level, owner, this.action.target(), this.action.count(), false, this::finish)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // Fall back to base craftItem on any error
        }
    }

    @Inject(method = "stopWork", at = @At("HEAD"))
    private void xx$clearCultivationState(CallbackInfo ci) {
        try {
            XiaoxiangActionHandler.onStopWork(this.companion);
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "validEnemy", at = @At("RETURN"), cancellable = true)
    private void xx$applyTacticalEnemyFilter(
            LivingEntity candidate, ServerPlayer owner, boolean defendMode, CallbackInfoReturnable<Boolean> cir) {
        if (candidate == null) {
            return;
        }
        try {
            if (Boolean.TRUE.equals(cir.getReturnValue())) {
                if (!XiaoxiangCombatTactics.shouldEngageTarget(
                        this.companion, this.action, candidate, owner, defendMode)) {
                    cir.setReturnValue(false);
                }
            } else if (!defendMode && XiaoxiangCombatTactics.isExplicitHuntAction(this.action)) {
                // Channel A explicit target hunting: also allow targeting specified neutral mobs/animals for material drops
                LivingEntity self = this.companion.asEntity();
                if (candidate.isAlive()
                        && candidate != self
                        && candidate != owner
                        && !(candidate instanceof Player)
                        && !(candidate instanceof AbstractVillager)
                        && !(candidate instanceof CompanionAgent)
                        && !CultivationCompanionGuards.isFriendlyPair(self, candidate)
                        && self.distanceToSqr(candidate) <= 324.0
                        && XiaoxiangCombatTactics.shouldEngageTarget(
                                this.companion, this.action, candidate, owner, false)) {
                    cir.setReturnValue(true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "engagePassiveThreat", at = @At("HEAD"), cancellable = true)
    private void xx$guardPassiveRetaliation(ServerPlayer owner, CallbackInfoReturnable<Boolean> cir) {
        try {
            LivingEntity self = this.companion.asEntity();
            LivingEntity threat = self.getLastHurtByMob();
            if ((threat == null || !threat.isAlive()) && owner != null) {
                threat = owner.getLastHurtByMob();
            }
            if (!XiaoxiangCombatTactics.shouldEngagePassiveThreat(this.companion, owner, threat)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "fight", at = @At("HEAD"), cancellable = true)
    private void xx$handleTacticalFight(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        try {
            if (XiaoxiangCombatTactics.handleFightTick(
                    this.companion,
                    this.action,
                    this.enemy,
                    level,
                    owner,
                    this.actionAge,
                    () -> this.enemy = null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
