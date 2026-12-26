package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.config.LlmProtocol;
import com.aicompanion.llm.ChatMessage;
import com.aicompanion.llm.MultiProtocolLlmClient;
import com.aicompanion.security.SensoryObservation;
import com.aicompanion.security.UnderlyingCodeSnapshot;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangLlmThrottle;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangPromptGuide;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MultiProtocolLlmClient.class, remap = false)
public abstract class MultiProtocolLlmClientMixin {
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
            String guide = XiaoxiangPromptGuide.guide(zh);
            messages.set(0, new ChatMessage(ChatMessage.Role.SYSTEM, first.content() + "\n" + guide));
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
        XiaoxiangLlmThrottle.paceOutgoingHttpRequest();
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
