package ae.mover.files;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ae.mover.security.IntegrationSettingsService;
import ae.mover.security.IntegrationSettingsService.Assistant;

/**
 * One question to the model server the administrator configured in «إعدادات التكامل ← المساعد الذكي», and to no other
 * (ADR-147). The answer is JSON or it is a failure said in words the person can act on.
 */
@Component
public class ModelClient {

    private static final int MAX_REQUEST = 12 * 1024 * 1024, MAX_RESPONSE = 2 * 1024 * 1024;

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
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public ModelClient(IntegrationSettingsService integration) {
        this.integration = integration;
    }

    public void waits(int... seconds) {
        waits = seconds.clone();
    }

    boolean ready() {
        Assistant c = integration.assistant();
        return Boolean.TRUE.equals(c.enabled()) && c.baseUrl() != null && c.model() != null && !Boolean.FALSE.equals(c.readFiles());
    }

    /** Whether the administrator switched file reading off while the assistant itself may be on. */
    boolean switchedOff() {
        return Boolean.FALSE.equals(integration.assistant().readFiles());
    }

    /** The server's name alone, shown before anything is sent to it. */
    String server() {
        try {
            URI u = URI.create(integration.assistant().baseUrl());
            return u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (RuntimeException e) {
            return null;
        }
    }

    String model() {
        return integration.assistant().model();
    }

    record Turn(String role, String text) {
    }

    JsonNode ask(String system, List<Turn> turns, boolean patient) throws ModelException, InterruptedException {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        turns.forEach(t -> messages.add(Map.of("role", t.role(), "content", t.text())));
        return send(model(), messages, patient);
    }

    private JsonNode send(String model, List<Map<String, Object>> messages, boolean patient) throws ModelException, InterruptedException {
        for (int i = 0;; i++) {
            try {
                return once(model, messages);
            } catch (ModelException e) {
                if (!patient || !e.passing || i >= waits.length) {
                    throw e;
                }
                Thread.sleep(Duration.ofSeconds(waits[i]));
            }
        }
    }

    private JsonNode once(String model, List<Map<String, Object>> messages) throws ModelException, InterruptedException {
        Assistant c = integration.assistant();
        if (!ready()) {
            throw new ModelException("المساعد الذكي غير مفعّل لقراءة الملفات.", true);
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("model", model);
        req.put("temperature", 0);
        req.put("stream", false);
        req.put("response_format", Map.of("type", "json_object"));
        req.put("messages", messages);
        HttpResponse<byte[]> r = post(c, req);
        if (r.statusCode() == 400 || r.statusCode() == 422) {
            // some servers do not know response_format: the same question without it
            req.remove("response_format");
            r = post(c, req);
        }
        int s = r.statusCode();
        if (s != 200) {
            throw switch (s) {
                case 401, 403 -> new ModelException("رفض خادم الذكاء الاصطناعي المفتاح المحفوظ (" + s + "). يراجعه مدير النظام في «إعدادات التكامل».", true);
                case 404 -> new ModelException("النموذج «" + model + "» غير موجود على خادم الذكاء الاصطناعي.", true);
                case 429 -> new ModelException("خادم الذكاء الاصطناعي مشغول أو بلغ حد الاستخدام (429). أعد المحاولة بعد قليل.", true, true);
                case 400, 413, 422 -> new ModelException("رفض خادم الذكاء الاصطناعي الطلب (" + s + ").", false);
                default -> new ModelException("رد خادم الذكاء الاصطناعي بخطأ (" + s + ").", false, s >= 500);
            };
        }
        if (r.body().length > MAX_RESPONSE) {
            throw new ModelException("رد خادم الذكاء الاصطناعي أكبر من المسموح.", false);
        }
        try {
            String a = json.readTree(r.body()).path("choices").path(0).path("message").path("content").asText("");
            return object(a);
        } catch (IOException e) {
            throw new ModelException("لم يكن رد الذكاء الاصطناعي مفهوماً.", false);
        }
    }

    /** The JSON object inside an answer: without the model's own thinking, a code fence or a sentence around it. */
    JsonNode object(String answer) throws ModelException {
        String a = answer.replaceAll("(?s)<think>.*?</think>", "");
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

    private HttpResponse<byte[]> post(Assistant c, Map<String, Object> req) throws ModelException, InterruptedException {
        try {
            byte[] body = json.writeValueAsBytes(req);
            if (body.length > MAX_REQUEST) {
                throw new ModelException("المحتوى أكبر من أن يُرسل دفعة واحدة.", false);
            }
            String url = c.baseUrl();
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
            // in the background, the person is not waiting on a request: long enough for a server without a graphics card
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url + "/chat/completions")).timeout(Duration.ofSeconds(300))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (c.apiKey() != null && !c.apiKey().isBlank()) {
                b.header("Authorization", "Bearer " + c.apiKey());
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException e) {
            throw new ModelException("لم يرد خادم الذكاء الاصطناعي خلال المهلة.", e instanceof java.net.http.HttpConnectTimeoutException);
        } catch (ConnectException e) {
            throw new ModelException("تعذر الوصول إلى خادم الذكاء الاصطناعي.", true, true);
        } catch (javax.net.ssl.SSLException e) {
            throw new ModelException("شهادة خادم الذكاء الاصطناعي غير موثوقة على هذا الخادم.", true);
        } catch (IOException | IllegalArgumentException e) {
            throw new ModelException("انقطع الاتصال بخادم الذكاء الاصطناعي.", false, true);
        }
    }
}
