package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.config.LlmApiProfile;
import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiCompanionManager;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.aicompanion.xiaoxiang.bridge.ProtectedBlockStore;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangGoalPlanner;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangLlmThrottle;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangSquadService;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AiCompanionManager.class, remap = false)
public abstract class AiCompanionManagerVisualsMixin {
    @ModifyVariable(
            method = "deterministicPlayerUuid(Ljava/util/UUID;Ljava/lang/String;)Ljava/util/UUID;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0)
    private static String xx$resolvePersistentSlotIdentity(String apiSlotId) {
        return CompanionRosterStore.resolveIdentitySlotId(apiSlotId);
    }

    @Redirect(
            method = "reconcilePlayerCompanions",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/config/AiCompanionConfig;usableApiProfiles()Ljava/util/List;"))
    private List<LlmApiProfile> xx$filterPrimarySleepInReconcile(AiCompanionConfig config) {
        return xx$filterSleepingPrimary(config);
    }

    @Redirect(
            method = "tickPendingRespawns",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/config/AiCompanionConfig;usableApiProfiles()Ljava/util/List;"))
    private List<LlmApiProfile> xx$filterPrimarySleepInRespawn(AiCompanionConfig config) {
        return xx$filterSleepingPrimary(config);
    }

    @Redirect(
            method = "probeConfiguredApis",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/config/AiCompanionConfig;usableApiProfiles()Ljava/util/List;"))
    private List<LlmApiProfile> xx$filterPrimarySleepInProbe(AiCompanionConfig config) {
        return xx$filterActiveApiProfiles(config);
    }

    @Redirect(
            method = "syncStatus",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/config/AiCompanionConfig;usableApiProfiles()Ljava/util/List;"))
    private List<LlmApiProfile> xx$filterApiHealthInSyncStatus(AiCompanionConfig config) {
        return xx$filterActiveApiProfiles(config);
    }

    @Inject(method = "warnFallbackIfDue", at = @At("HEAD"), cancellable = true)
    private void xx$suppressWarningForLocalOnlySlot(
            @Coerce Object world,
            ServerPlayer owner,
            String slotId,
            String companionName,
            String detail,
            CallbackInfo ci) {
        if (slotId != null && CompanionRosterStore.isApiDisabled(slotId)) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "startTurn(Lcom/aicompanion/entity/AiCompanionManager$WorldRuntime;Lnet/minecraft/server/level/ServerPlayer;Lcom/aicompanion/entity/CompanionAgent;Ljava/lang/String;ZZZZZ)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/config/LlmApiProfile;toSingleLlmConfig(Lcom/aicompanion/config/AiCompanionConfig;)Lcom/aicompanion/config/AiCompanionConfig;"))
    private AiCompanionConfig xx$routeLocalOnlySlotInStartTurn(
            LlmApiProfile profile, AiCompanionConfig baseConfig) {
        AiCompanionConfig single = profile.toSingleLlmConfig(baseConfig);
        if (profile != null && CompanionRosterStore.isApiDisabled(profile.id)) {
            single.enabled = true;
            single.offlineFallbackCompanion = true;
            single.llmBaseUrl = "";
            single.llmApiKey = "";
            single.llmModel = CompanionRosterStore.LOCAL_BYPASS_MODEL_MARKER;
            if (single.extraApiProfiles != null) {
                single.extraApiProfiles.clear();
            }
        }
        return single;
    }

    @Unique
    private static List<LlmApiProfile> xx$filterActiveApiProfiles(AiCompanionConfig config) {
        List<LlmApiProfile> list = xx$filterSleepingPrimary(config);
        if (list.isEmpty()) {
            return list;
        }
        List<LlmApiProfile> filtered = new ArrayList<>(list.size());
        for (LlmApiProfile profile : list) {
            if (profile != null && !CompanionRosterStore.isApiDisabled(profile.id)) {
                filtered.add(profile);
            }
        }
        return filtered;
    }

    @Unique
    private static List<LlmApiProfile> xx$filterSleepingPrimary(AiCompanionConfig config) {
        List<LlmApiProfile> list = config.usableApiProfiles();
        if (!CompanionRosterStore.isPrimarySleeping() || list.isEmpty()) {
            return list;
        }
        List<LlmApiProfile> filtered = new ArrayList<>(list.size());
        for (LlmApiProfile profile : list) {
            if (profile != null && !"api-1".equals(profile.id)) {
                filtered.add(profile);
            }
        }
        return filtered;
    }
    @Inject(method = "refreshCompanionVisuals", at = @At("TAIL"))
    private void xx$applyCustomDisplayName(
            CompanionAgent companion,
            AiGirlPersona persona,
            String displayName,
            boolean playerAgent,
            String apiSlotId,
            AiCompanionConfig config,
            CallbackInfo ci) {
        if (companion == null || apiSlotId == null || apiSlotId.isBlank()) {
            return;
        }
        String customName = CompanionRosterStore.getCustomName(apiSlotId);
        if (customName.isBlank()) {
            return;
        }
        if (companion instanceof AiPlayerEntity ai) {
            ai.setDisplayName(customName);
        } else if (companion instanceof AiCompanionEntity entity) {
            entity.setCustomName(Component.literal(customName));
        }
    }

    @Inject(method = "spawnRealAiPlayer", at = @At("RETURN"))
    private void xx$ensureSpawnedAiPlayerAlive(
            @Coerce Object world,
            ServerPlayer owner,
            AiGirlPersona persona,
            String displayName,
            String apiSlotId,
            int slotIndex,
            boolean announceJoin,
            UUID forcedUuid,
            CallbackInfoReturnable<AiPlayerEntity> cir) {
        AiPlayerEntity spawned = cir.getReturnValue();
        if (spawned == null) {
            return;
        }
        CultivationCompanionGuards.sanitizeRevivedAiPlayer(spawned, "spawn-return");
        CultivationCompanionGuards.ensureOriginInitialized(spawned);
    }

    @Inject(method = "requestChat", at = @At("HEAD"))
    private void xx$interceptBlockProhibitionChat(
            ServerPlayer player,
            String message,
            boolean publicChat,
            int targetEntityId,
            CallbackInfo ci) {
        try {
            ProtectedBlockStore.handleChatProhibition(player, message);
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "nextSurvivalStep", at = @At("HEAD"), cancellable = true)
    private static void xx$useCultivationNextStep(
            CompanionAgent companion, ServerLevel level, CallbackInfoReturnable<AiActionCommand> cir) {
        try {
            if (companion != null && level != null) {
                cir.setReturnValue(XiaoxiangGoalPlanner.nextCultivationStep(companion, level));
            }
        } catch (Throwable ignored) {
        }
    }

    @ModifyVariable(
            method = "startTurn(Lcom/aicompanion/entity/AiCompanionManager$WorldRuntime;Lnet/minecraft/server/level/ServerPlayer;Lcom/aicompanion/entity/CompanionAgent;Ljava/lang/String;ZZZZZ)V",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0)
    private String xx$replaceVanillaAutonomousPrompt(String input) {
        try {
            if (XiaoxiangLlmThrottle.isInternalAutonomousPrompt(input)) {
                return XiaoxiangGoalPlanner.cultivationAutonomousPrompt(input);
            }
        } catch (Throwable ignored) {
        }
        return input;
    }

    @Inject(
            method = "startTurn(Lcom/aicompanion/entity/AiCompanionManager$WorldRuntime;Lnet/minecraft/server/level/ServerPlayer;Lcom/aicompanion/entity/CompanionAgent;Ljava/lang/String;ZZZZZ)V",
            at = @At("HEAD"),
            cancellable = true)
    private void xx$throttleAutonomousTurns(
            @Coerce Object world,
            ServerPlayer owner,
            CompanionAgent companion,
            String input,
            boolean publicChat,
            boolean autonomous,
            boolean silent,
            boolean allowVision,
            boolean fromBanter,
            CallbackInfo ci) {
        try {
            if ((autonomous || fromBanter)
                    && companion != null
                    && CompanionRosterStore.isApiDisabled(companion.apiSlotId())) {
                ci.cancel();
                return;
            }
            if (!autonomous && !fromBanter && companion != null) {
                XiaoxiangSquadService.markPlayerOrder(companion);
            }
            if (autonomous && XiaoxiangLlmThrottle.shouldSuppressAutonomousTurn(companion, true)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "maybeTriggerTeammateBanter", at = @At("HEAD"), cancellable = true)
    private void xx$throttleTeammateBanter(
            @Coerce Object world,
            ServerPlayer owner,
            CompanionAgent speaker,
            String replyText,
            CallbackInfo ci) {
        try {
            if ((speaker != null && CompanionRosterStore.isApiDisabled(speaker.apiSlotId()))
                    || XiaoxiangLlmThrottle.shouldSuppressBanter()) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
