package ae.mover.assistant;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import ae.mover.security.IntegrationSettingsService.Assistant;

/**
 * «اختبار الاتصال» for the assistant (owner, 20 Nov 2026): one word is asked of the model exactly as a real question is
 * (ADR-176), so a good test means the assistant works. Nothing of the person's or the guide's is sent.
 */
@Component
public class AssistantTester {

    private final ModelServer server;

    public AssistantTester(ModelServer server) {
        this.server = server;
    }

    public Map<String, Object> test(Assistant in) {
        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.nanoTime();
        if (in == null || in.baseUrl() == null || in.baseUrl().isBlank()) {
            return said(out, false, "URL", "اكتب عنوان خادم النموذج أولاً.");
        }
        String typed = in.model() == null || in.model().isBlank() ? null : in.model().strip();
        Duration wait = Duration.ofSeconds(Math.max(5, Math.min(300, in.timeoutSeconds() == null ? 60 : in.timeoutSeconds())));
        out.put("url", in.baseUrl().strip());
        try {
            try {
                server.ask(in, List.of(Map.of("role", "system", "content", "Reply with one word."), Map.of("role", "user", "content", "Say: ready")), false, 0, wait);
            } catch (ModelServer.Refused e) {
                if (e.why != ModelServer.Why.EMPTY) {
                    throw e;
                } // it ran and thought aloud only: the server and the model are there
            }
            said(out, true, "MODEL", "خادم النموذج يستجيب");
            ModelServer.Used u = server.used(in);
            if (u != null) {
                out.put("url", u.url());
                out.put("model", u.model());
                out.put("knownModel", typed == null || typed.equals(u.model()));
            }
        } catch (ModelServer.Refused e) {
            out.put("status", e.status);
            List<String> names = List.of();
            if (e.why == ModelServer.Why.MODEL) {
                try {
                    names = server.models(in, Duration.ofSeconds(8)).stream().filter(ModelServer::chats).toList();
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                }
                out.put("models", names);
            }
            said(out, false, e.why.name(), switch (e.why) {
                case KEY -> "رفض خادم النموذج المفتاح. اكتب المفتاح الذي يعطيه مسؤول الخادم.";
                case MODEL -> names.isEmpty() ? "الخادم يستجيب، لكن لا نموذج عليه بهذا الاسم." : "الخادم يستجيب، لكن لا نموذج عليه بهذا الاسم. اختر من نماذجه:";
                case BUSY -> "خادم النموذج مشغول الآن. أعد الاختبار بعد قليل.";
                case NO_CHAT -> "يوجد خادم على هذا العنوان، لكن لا محادثة مع نموذج فيه. راجع العنوان والمنفذ.";
                default -> "رد خادم النموذج بخطأ: " + e.status;
            });
        } catch (java.net.http.HttpConnectTimeoutException | java.net.ConnectException e) {
            said(out, false, "CONNECT", "تعذّر الوصول إلى خادم النموذج. راجع العنوان والمنفذ والشبكة بين الخادمين.");
        } catch (java.net.http.HttpTimeoutException e) {
            said(out, false, "TIMEOUT", "خادم النموذج موجود ولم يرد خلال " + wait.toSeconds() + " ثانية. قد يكون يحمّل النموذج: أعد الاختبار أو زد المهلة.");
        } catch (IOException | IllegalArgumentException e) {
            if (ModelServer.certificate(e)) {
                // the exact reason, and the certificate to trust, come from the check of the certificate (ADR-174)
                out.put("url", ModelServer.withScheme(in.baseUrl()).replaceFirst("(?i)^http://", "https://"));
                said(out, false, "CERTIFICATE", "يجيب خادم النموذج، لكن شهادته غير مقبولة على هذا الخادم.");
            } else {
                said(out, false, "CONNECT", "تعذّر الوصول إلى خادم النموذج. راجع العنوان والمنفذ والشبكة بين الخادمين.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            said(out, false, "CONNECT", "توقف الاختبار.");
        }
        out.put("elapsedMs", (System.nanoTime() - t0) / 1_000_000);
        return out;
    }

    private static Map<String, Object> said(Map<String, Object> out, boolean ok, String step, String message) {
        out.put("ok", ok);
        out.put("step", step);
        out.put("message", message);
        return out;
    }
}
