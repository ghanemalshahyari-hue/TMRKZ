package ae.mover.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import ae.mover.knowledge.KnowledgeService;

/** «المساعد الذكي» against a stand-in OpenAI-compatible server (ADR-056): what the model is given, what comes back. */
class AssistantServiceTest {

    HttpServer server;
    final AtomicReference<String> lastRequest = new AtomicReference<>();
    final AtomicReference<String> lastAuth = new AtomicReference<>();
    volatile String reply = "{\"choices\":[{\"message\":{\"content\":\"<think>خطوات</think>1. افتح «مصفوفة الوحدات».\"}}]}";
    volatile int code = 200;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            lastRequest.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.createContext("/v1/models", ex -> {
            byte[] b = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private AssistantService service(String key) {
        return build(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", "qwen2.5:7b", key);
    }

    private AssistantService build(boolean enabled, String url, String model, String key) {
        ae.mover.security.IntegrationSettingsService integration = org.mockito.Mockito.mock(ae.mover.security.IntegrationSettingsService.class);
        org.mockito.Mockito.when(integration.modelHttp()).thenReturn(java.net.http.HttpClient.newHttpClient());
        ae.mover.security.IntegrationSettingsService.Assistant cfg = new ae.mover.security.IntegrationSettingsService.Assistant(enabled, url, model, key, 10);
        org.mockito.Mockito.when(integration.assistant()).thenReturn(cfg);
        return new AssistantService(new KnowledgeService(), null, integration, new ModelServer(integration));
    }

    @Test
    @DisplayName("AI-1: the model gets the system rules, the cited guides and the question; its reasoning tags are removed")
    void grounded() throws Exception {
        KnowledgeService k = new KnowledgeService();
        List<KnowledgeService.Hit> hits = k.search("كيف اضيف مستخدم للوحده", d -> true, 2);
        ae.mover.security.IntegrationSettingsService.Assistant cfg = new ae.mover.security.IntegrationSettingsService.Assistant(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", "qwen2.5:7b", "secret-key", 10);
        String answer = service("secret-key").complete("كيف أضيف مستخدماً؟", hits, cfg);
        assertThat(answer).isEqualTo("1. افتح «مصفوفة الوحدات».");
        String sent = lastRequest.get();
        assertThat(sent).contains("\"model\":\"qwen2.5:7b\"").contains("مساعد تمركز").contains("tmrkz://okf/how-to/add-user")
                .contains("كيف أضيف مستخدماً؟").contains("\"stream\":false");
        assertThat(lastAuth.get()).isEqualTo("Bearer secret-key");
        assertThat(service("secret-key").status()).containsEntry("reachable", true).containsEntry("model", "qwen2.5:7b");
    }

    @Test
    @DisplayName("AI-2: a failing or empty server is an error the caller turns into the guide's own answer")
    void failures() {
        KnowledgeService k = new KnowledgeService();
        List<KnowledgeService.Hit> hits = k.search("اشعارات سطح المكتب", d -> true, 1);
        ae.mover.security.IntegrationSettingsService.Assistant cfg = new ae.mover.security.IntegrationSettingsService.Assistant(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", "qwen2.5:7b", "", 10);
        code = 500;
        assertThatThrownBy(() -> service("").complete("سؤال", hits, cfg)).isInstanceOf(IOException.class);
        code = 200;
        reply = "{\"choices\":[{\"message\":{\"content\":\"<think>only</think>\"}}]}";
        assertThatThrownBy(() -> service("").complete("سؤال", hits, cfg)).isInstanceOf(IOException.class).hasMessageContaining("empty");
        assertThat(lastAuth.get()).as("no key, no header").isNull();
        AssistantService off = build(false, "http://127.0.0.1:1/v1", "m", "");
        assertThat(off.status()).containsEntry("enabled", false).containsEntry("reachable", false);
    }

    @Test
    @DisplayName("AI-3 (ADR-130): no reply is written in advance — a question no guide matches still reaches the model with the screen's guide and the overview; at most three documents")
    void alwaysTheModelFromTheGuide() {
        assertThat(AssistantService.SYSTEM).doesNotContain("لم أجد إجابة موثقة").contains("دليل تمركز");
        ae.mover.security.IntegrationSettingsService integration = org.mockito.Mockito.mock(ae.mover.security.IntegrationSettingsService.class);
        org.mockito.Mockito.when(integration.modelHttp()).thenReturn(java.net.http.HttpClient.newHttpClient());
        org.mockito.Mockito.when(integration.assistant()).thenReturn(new ae.mover.security.IntegrationSettingsService.Assistant(true,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", "qwen2.5:7b", "", 10));
        AssistantService s = new AssistantService(new KnowledgeService(), org.mockito.Mockito.mock(ae.mover.audit.AuditService.class), integration, new ModelServer(integration));
        ae.mover.access.AccessContext ctx = org.mockito.Mockito.mock(ae.mover.access.AccessContext.class);
        AssistantService.Answer a = s.ask(ctx, "مرحبا", "home", d -> true);
        assertThat(a.mode()).as("the model answered").isEqualTo("MODEL");
        assertThat(a.sources()).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        assertThat(a.sources().stream().map(h -> h.doc().resource())).contains("tmrkz://okf/how-to/home");
        assertThat(a.sources().stream().map(h -> h.doc().resource())).contains(AssistantService.OVERVIEW);
        assertThat(lastRequest.get()).contains("tmrkz://okf/concept/overview");
        // a question close to a guide brings that guide, without most of its words having to match
        assertThat(new KnowledgeService().rank("نسيت كيف ارسل طلب اعادة تمركز للوحدة", d -> true, 5).stream().map(h -> h.doc().resource()))
                .contains("tmrkz://okf/how-to/restationing");
        // the verb and plural forms meet the guide: «أحذف وحدة» finds «البدء من جديد: حذف الوحدات»
        assertThat(new KnowledgeService().rank("كيف أحذف وحدة تجريبية", d -> true, 3).stream().map(h -> h.doc().resource()))
                .contains("tmrkz://okf/how-to/start-fresh");
    }
}
