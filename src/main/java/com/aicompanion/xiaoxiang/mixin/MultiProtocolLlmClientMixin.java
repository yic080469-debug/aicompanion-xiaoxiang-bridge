package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.config.ApiEndpoint;
import com.aicompanion.config.LlmProtocol;
import com.aicompanion.llm.ChatMessage;
import com.aicompanion.llm.MultiProtocolLlmClient;
import com.aicompanion.security.SensoryObservation;
import com.aicompanion.security.UnderlyingCodeSnapshot;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangGoalPlanner;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangLlmThrottle;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangPromptGuide;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MultiProtocolLlmClient.class, remap = false)
public abstract class MultiProtocolLlmClientMixin {
    @Unique
    private static final ThreadLocal<Boolean> XX_LOCAL_OPENAI_REQUEST = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = "turn", at = @At("RETURN"))
    private void xx$appendCultivationSystemGuide(
            AiCompanionConfig settings,
            List<ChatMessage> history,
            SensoryObservation observation,
            Supplier<UnderlyingCodeSnapshot> inspection,
            String playerInput,
            String visionJpegBase64,
            boolean zh,
            CallbackInfoReturnable<List<ChatMessage>> cir) {
        try {
            List<ChatMessage> messages = cir.getReturnValue();
            if (messages == null || messages.isEmpty()) {
                return;
            }
            ChatMessage first = messages.get(0);
            if (first == null || first.role() != ChatMessage.Role.SYSTEM) {
                return;
            }
            String cleanedBase = XiaoxiangGoalPlanner.sanitizeSystemPromptForCultivation(first.content(), zh);
            String guide = XiaoxiangPromptGuide.guide(zh);
            messages.set(0, new ChatMessage(ChatMessage.Role.SYSTEM, cleanedBase + "\n" + guide));
        } catch (Throwable ignored) {
            // Keep base LLM prompt intact on any error
        }
    }

    @Inject(method = "buildRequest", at = @At("HEAD"))
    private static void xx$paceOutgoingRequest(
            AiCompanionConfig settings,
            List<ChatMessage> messages,
            int maxTokens,
            CallbackInfoReturnable<HttpRequest> cir) {
        boolean localOpenAi = xx$isLocalOpenAi(settings);
        XX_LOCAL_OPENAI_REQUEST.set(localOpenAi);
        if (!localOpenAi) {
            XiaoxiangLlmThrottle.paceOutgoingHttpRequest();
        }
    }

    @Redirect(
            method = "buildRequest",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/gson/Gson;toJson(Lcom/google/gson/JsonElement;)Ljava/lang/String;"))
    private static String xx$injectLocalOllamaNoThink(Gson gson, JsonElement element) {
        boolean localOpenAi = Boolean.TRUE.equals(XX_LOCAL_OPENAI_REQUEST.get());
        XX_LOCAL_OPENAI_REQUEST.remove();
        if (localOpenAi && element instanceof JsonObject obj) {
            if (!obj.has("reasoning_effort")) {
                obj.addProperty("reasoning_effort", "none");
            }
            if (!obj.has("think")) {
                obj.addProperty("think", false);
            }
        }
        return gson.toJson(element);
    }

    @Unique
    private static boolean xx$isLocalOpenAi(AiCompanionConfig settings) {
        if (settings == null || settings.llmProtocol != LlmProtocol.OPENAI_COMPATIBLE) {
            return false;
        }
        if (settings.llmBaseUrl == null || settings.llmBaseUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = ApiEndpoint.parse(settings.llmBaseUrl);
            return uri != null && ApiEndpoint.isLoopback(uri);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Inject(method = "httpFailure", at = @At("HEAD"))
    private static void xx$recordHttpRateLimit(int status, CallbackInfoReturnable<?> cir) {
        if (status == 429 || status == 503) {
            XiaoxiangLlmThrottle.recordRateLimit(status);
        }
    }

    @Inject(method = "responseText", at = @At("HEAD"))
    private static void xx$recordHttpSuccess(LlmProtocol protocol, String body, CallbackInfoReturnable<String> cir) {
        XiaoxiangLlmThrottle.recordSuccess();
    }
}
