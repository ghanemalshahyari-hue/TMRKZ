package ae.mover.files;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ae.mover.assistant.ModelServer;
import ae.mover.security.IntegrationSettingsService;
import ae.mover.security.IntegrationSettingsService.Assistant;

/**
 * One question to the model server the administrator configured in «إعدادات التكامل ← المساعد الذكي», and to no other
 * (ADR-147). The answer is JSON or it is a failure said in words the person can act on.
 */
@Component
public class ModelClient {

    private static final int MAX_REQUEST = 12 * 1024 * 1024;

    /** {@code getMessage()}: Arabic, for the person. {@code stop}: asking again now would fail the same way. */
    public static class ModelException extends Exception {
        private static final long serialVersionUID = 1L;
        final boolean stop;
        /** Worth waiting for: the server is busy or was cut off, not refusing. */
        final boolean passing;

        ModelException(String message, boolean stop) {
            this(message, stop, false);
        }

        ModelException(String message, boolean stop, boolean passing) {
            super(message);
            this.stop = stop;
            this.passing = passing;
        }
    }

    /** Seconds between tries of a background reading when the server is busy; a person waiting for an answer is told at once. */
    private volatile int[] waits = {5, 20, 60};

    private final IntegrationSettingsService integration;
    private final ModelServer server;
    private final ObjectMapper json = new ObjectMapper();

    public ModelClient(IntegrationSettingsService integration, ModelServer server) {
        this.server = server;
        this.integration = integration;
    }

    public void waits(int... seconds) {
        waits = seconds.clone();
    }

    boolean ready() {
        Assistant c = integration.assistant();
        return Boolean.TRUE.equals(c.enabled()) && c.baseUrl() != null && !c.baseUrl().isBlank() && !Boolean.FALSE.equals(c.readFiles());
    }

    /** Whether the administrator switched file reading off while the assistant itself may be on. */
    boolean switchedOff() {
        return Boolean.FALSE.equals(integration.assistant().readFiles());
    }

    /** The server's name alone, shown before anything is sent to it. */
    String server() {
        return ModelServer.host(integration.assistant().baseUrl());
    }

    /** The name the server itself gives the model, once it has answered. */
    String model() {
        Assistant c = integration.assistant();
        ModelServer.Used u = server.used(c);
        return u != null && u.model() != null ? u.model() : c.model();
    }

    record Turn(String role, String text) {
    }

    JsonNode ask(String system, List<Turn> turns, boolean patient) throws ModelException, InterruptedException {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        turns.forEach(t -> messages.add(Map.of("role", t.role(), "content", t.text())));
        return send(messages, patient);
    }

    private JsonNode send(List<Map<String, Object>> messages, boolean patient) throws ModelException, InterruptedException {
        for (int i = 0;; i++) {
            try {
                return once(messages);
            } catch (ModelException e) {
                if (!patient || !e.passing || i >= waits.length) {
                    throw e;
                }
                Thread.sleep(Duration.ofSeconds(waits[i]));
            }
        }
    }

    private JsonNode once(List<Map<String, Object>> messages) throws ModelException, InterruptedException {
        Assistant c = integration.assistant();
        if (!ready()) {
            throw new ModelException("المساعد الذكي غير مفعّل لقراءة الملفات.", true);
        }
        int size = messages.stream().mapToInt(m -> String.valueOf(m.get("content")).getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
        if (size > MAX_REQUEST) {
            throw new ModelException("المحتوى أكبر من أن يُرسل دفعة واحدة.", false);
        }
        try {
            // in the background, the person is not waiting on a request: long enough for a server without a graphics card
            return object(server.ask(c, messages, true, 0, Duration.ofSeconds(300)));
        } catch (ModelServer.Refused e) {
            String code = e.status > 0 ? " (" + e.status + ")" : "";
            throw switch (e.why) {
                case KEY -> new ModelException("رفض خادم الذكاء الاصطناعي المفتاح المحفوظ" + code + ". يراجعه مدير النظام في «إعدادات التكامل».", true);
                case MODEL -> new ModelException("النموذج «" + c.model() + "» غير موجود على خادم الذكاء الاصطناعي.", true);
                case NO_CHAT -> new ModelException("لا محادثة مع نموذج على عنوان خادم الذكاء الاصطناعي المحفوظ. يراجعه مدير النظام في «إعدادات التكامل».", true);
                case BUSY -> new ModelException("خادم الذكاء الاصطناعي مشغول أو بلغ حد الاستخدام" + code + ". أعد المحاولة بعد قليل.", true, true);
                case EMPTY -> new ModelException("لم يكن رد الذكاء الاصطناعي مفهوماً.", false);
                case TOO_LONG, REFUSED -> new ModelException("رفض خادم الذكاء الاصطناعي الطلب" + code + ".", false);
                case ERROR -> new ModelException("رد خادم الذكاء الاصطناعي بخطأ" + code + ".", false, e.status >= 500);
            };
        } catch (HttpTimeoutException e) {
            throw new ModelException("لم يرد خادم الذكاء الاصطناعي خلال المهلة.", e instanceof java.net.http.HttpConnectTimeoutException);
        } catch (ConnectException e) {
            throw new ModelException("تعذر الوصول إلى خادم الذكاء الاصطناعي.", true, true);
        } catch (IOException | IllegalArgumentException e) {
            if (ModelServer.certificate(e)) {
                throw new ModelException("شهادة خادم الذكاء الاصطناعي غير موثوقة على هذا الخادم.", true);
            }
            throw new ModelException("انقطع الاتصال بخادم الذكاء الاصطناعي.", false, true);
        }
    }

    /** The JSON object inside an answer: without a code fence or a sentence around it. */
    JsonNode object(String answer) throws ModelException {
        String a = answer;
        int from = a.indexOf('{'), to = a.lastIndexOf('}');
        if (from >= 0 && to > from) {
            try {
                return json.readTree(a.substring(from, to + 1));
            } catch (IOException e) {
                // said below
            }
        }
        throw new ModelException("لم يكن رد الذكاء الاصطناعي مفهوماً.", false);
    }
}
