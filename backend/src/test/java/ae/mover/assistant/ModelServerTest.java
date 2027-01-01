package ae.mover.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ae.mover.security.IntegrationSettingsService;
import ae.mover.security.IntegrationSettingsService.Assistant;

/** Any model server the administrator has is accepted as it is (owner, 1 Jan 2027; ADR-176). */
class ModelServerTest {

    record Said(int status, String body) {
    }

    interface Server {
        Said on(String path, String body, HttpExchange ex);
    }

    static final List<Map<String, String>> Q = List.of(Map.of("role", "system", "content", "القواعد"), Map.of("role", "user", "content", "السؤال"));
    static final String OK = "{\"choices\":[{\"message\":{\"content\":\"تم\"},\"finish_reason\":\"stop\"}]}";
    static final Said NONE = new Said(404, "{\"detail\":\"Not Found\"}");

    HttpServer server;
    volatile Server like = (p, b, x) -> NONE;
    final ConcurrentLinkedQueue<String> asked = new ConcurrentLinkedQueue<>();
    ModelServer models;
    AssistantTester tester;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            asked.add(ex.getRequestURI() + " " + body);
            Said s = like.on(ex.getRequestURI().getPath(), body, ex);
            byte[] b = s.body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(s.status, b.length == 0 ? -1 : b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        IntegrationSettingsService i = Mockito.mock(IntegrationSettingsService.class);
        Mockito.when(i.modelHttp()).thenReturn(HttpClient.newHttpClient());
        models = new ModelServer(i);
        tester = new AssistantTester(models);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String at() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private Assistant cfg(String url, String model, String key) {
        return new Assistant(true, url, model, key, 10);
    }

    private String ask(String url, String model, String key) throws Exception {
        return models.ask(cfg(url, model, key), Q, false, 0, Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("MS-1: the address in any form: with or without http://, /v1, a closing slash or the whole path of the chat")
    void addresses() throws Exception {
        like = (p, b, x) -> p.equals("/v1/chat/completions") ? new Said(200, OK) : NONE;
        for (String u : List.of("http://" + at() + "/v1", "http://" + at(), at(), at() + "/v1/", " " + at() + "/v1/chat/completions ", "http://" + at() + "/v1/models",
                "http://" + at() + "/api")) {
            assertThat(ask(u, "m", null)).as(u).isEqualTo("تم");
        }
        // a path of its own, behind a gateway; and the query the address carries
        like = (p, b, x) -> p.equals("/ai/gw/chat/completions") && "api-version=1".equals(x.getRequestURI().getQuery()) ? new Said(200, OK) : NONE;
        assertThat(ask("http://" + at() + "/ai/gw/chat/completions?api-version=1", "m", null)).isEqualTo("تم");
        // what worked is remembered: the next question goes straight there
        asked.clear();
        ask("http://" + at() + "/ai/gw/chat/completions?api-version=1", "m", null);
        assertThat(asked).hasSize(1);
    }

    @Test
    @DisplayName("MS-2: Ollama's own way, Anthropic's and the Responses way are found without being named")
    void kinds() throws Exception {
        like = (p, b, x) -> p.equals("/api/chat") && b.contains("\"stream\":false") ? new Said(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"أولاما\"},\"done\":true}") : NONE;
        assertThat(ask(at(), "m", null)).isEqualTo("أولاما");
        like = (p, b, x) -> p.equals("/v1/messages") && b.contains("\"max_tokens\"") && b.contains("\"system\":\"القواعد\"") && "k".equals(x.getRequestHeaders().getFirst("x-api-key"))
                ? new Said(200, "{\"content\":[{\"type\":\"thinking\",\"thinking\":\"سر\"},{\"type\":\"text\",\"text\":\"رسالة\"}]}") : p.equals("/v1/messages") ? new Said(401, "{}") : NONE;
        assertThat(ask("http://" + at() + "/v1", "m2", "k")).isEqualTo("رسالة");
        like = (p, b, x) -> p.equals("/v1/responses") && b.contains("\"input\"") ? new Said(200,
                "{\"error\":null,\"output\":[{\"type\":\"reasoning\"},{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"ردود\"}]}]}") : NONE;
        assertThat(ask("http://" + at() + "/v1", "m3", null)).isEqualTo("ردود");
    }

    @Test
    @DisplayName("MS-3: a model that refuses an option is asked without it: the JSON mode, the temperature, the rules apart from the question")
    void options() throws Exception {
        like = (p, b, x) -> !p.equals("/v1/chat/completions") ? NONE : b.contains("response_format") || b.contains("temperature")
                ? new Said(400, "{\"error\":{\"message\":\"Unsupported parameter\"}}") : b.contains("\"role\":\"system\"")
                ? new Said(500, "{\"error\":\"System role not supported by the chat template\"}") : new Said(200, OK);
        assertThat(models.ask(cfg(at(), "gemma", null), Q, true, 0, Duration.ofSeconds(10))).isEqualTo("تم");
        assertThat(asked.stream().reduce((a, b) -> b).orElseThrow()).contains("القواعد").contains("السؤال");
        asked.clear();
        models.ask(cfg(at(), "gemma", null), Q, true, 0, Duration.ofSeconds(10));
        assertThat(asked).as("remembered").hasSize(1);
    }

    @Test
    @DisplayName("MS-4: the answer in any shape: in pieces, in parts, thinking aloud in any manner, or filed under the reasoning")
    void shapes() throws Exception {
        for (String body : List.of(
                "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"ت\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"م\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n",
                "{\"message\":{\"content\":\"ت\"},\"done\":false}\n{\"message\":{\"content\":\"م\"},\"done\":true}\n",
                "{\"choices\":[{\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"تم\"}]}}]}",
                "{\"choices\":[{\"message\":{\"content\":\"أفكر أولاً</think>\\n\\nتم\"}}]}",
                "{\"choices\":[{\"message\":{\"content\":\"<|channel|>analysis<|message|>أفكر<|end|><|start|>assistant<|channel|>final<|message|>تم<|return|>\"}}]}",
                "{\"choices\":[{\"message\":{\"content\":null,\"reasoning_content\":\"تم\"},\"finish_reason\":\"stop\"}]}",
                "{\"choices\":[{\"text\":\"تم\"}]}", "{\"response\":\"تم\"}", "[{\"generated_text\":\"تم\"}]")) {
            like = (p, b, x) -> p.equals("/v1/chat/completions") ? new Said(200, body) : NONE;
            assertThat(ask(at(), "m", null)).as(body).isEqualTo("تم");
        }
        // cut off while thinking: the thinking is not shown as an answer
        like = (p, b, x) -> p.equals("/v1/chat/completions") ? new Said(200, "{\"choices\":[{\"message\":{\"content\":null,\"reasoning_content\":\"أفكر\"},\"finish_reason\":\"length\"}]}") : NONE;
        assertThatThrownBy(() -> ask(at(), "m", null)).hasMessageContaining("empty");
    }

    @Test
    @DisplayName("MS-5: the model's name: none typed, typed a little differently, or not there; a server with several offers its names")
    void names() throws Exception {
        like = (p, b, x) -> p.equals("/v1/models") ? new Said(200, "{\"data\":[{\"id\":\"bge-m3\"},{\"id\":\"Qwen/Qwen3-32B\"}]}") : !p.equals("/v1/chat/completions") ? NONE
                : b.contains("\"model\":\"Qwen/Qwen3-32B\"") ? new Said(200, OK) : new Said(404, "{\"message\":\"The model `x` does not exist.\"}");
        for (String typed : new String[] {null, "", "qwen3-32b", "qwen3", "any-name"}) {
            Map<String, Object> t = tester.test(cfg(at(), typed, null));
            assertThat(t).as("typed " + typed + ": " + t).containsEntry("ok", true).containsEntry("model", "Qwen/Qwen3-32B");
        }
        like = (p, b, x) -> p.equals("/v1/models") ? new Said(200, "{\"data\":[{\"id\":\"a-1\"},{\"id\":\"b-1\"}]}") : p.equals("/v1/chat/completions")
                ? new Said(404, "{\"message\":\"The model `x` does not exist.\"}") : NONE;
        Map<String, Object> t = tester.test(cfg("http://" + at(), "zzz", null));
        assertThat(t).containsEntry("ok", false).containsEntry("step", "MODEL").containsEntry("models", List.of("a-1", "b-1"));
    }

    @Test
    @DisplayName("MS-6: the key as the server takes it, pasted with «Bearer» or not; a refused key, a busy server and a page that is not a model are each said")
    void keys() throws Exception {
        like = (p, b, x) -> !p.equals("/v1/chat/completions") ? NONE : "k1".equals(x.getRequestHeaders().getFirst("api-key")) ? new Said(200, OK) : new Said(401, "{}");
        assertThat(ask(at(), "m", "k1")).isEqualTo("تم");
        like = (p, b, x) -> !p.equals("/v1/chat/completions") ? NONE : "Bearer k2".equals(x.getRequestHeaders().getFirst("Authorization")) ? new Said(200, OK) : new Said(401, "{}");
        assertThat(ask(at(), "m", "Bearer k2")).isEqualTo("تم");
        assertThat(tester.test(cfg(at(), "m", "no"))).containsEntry("ok", false).containsEntry("step", "KEY");
        like = (p, b, x) -> new Said(503, "");
        assertThat(tester.test(cfg(at(), "m", null))).containsEntry("step", "BUSY");
        like = (p, b, x) -> new Said(200, "<html>مرحبا</html>");
        assertThat(tester.test(cfg(at(), "m", null))).containsEntry("step", "NO_CHAT");
        assertThat(tester.test(cfg("http://127.0.0.1:1", "m", null))).containsEntry("step", "CONNECT");
    }

    @Test
    @DisplayName("MS-7: https is never given up for http, and a redirect is followed on the same machine only")
    void safe() throws Exception {
        assertThat(ModelServer.origins("https://ai.local:8443/v1")).containsExactly("https://ai.local:8443");
        assertThat(ModelServer.origins("ai.local:8000")).containsExactly("https://ai.local:8000", "http://ai.local:8000");
        assertThat(ModelServer.origins("http://localhost:11434/v1")).startsWith("http://localhost:11434", "http://host.docker.internal:11434");
        like = (p, b, x) -> {
            if (p.equals("/v1/chat/completions")) {
                x.getResponseHeaders().add("Location", "/v1/chat/completions/");
                return new Said(307, "");
            }
            return p.equals("/v1/chat/completions/") && b.contains("السؤال") ? new Said(200, OK) : NONE;
        };
        assertThat(ask(at(), "m", null)).isEqualTo("تم");
        like = (p, b, x) -> {
            x.getResponseHeaders().add("Location", "http://elsewhere.invalid/v1/chat/completions");
            return new Said(307, "");
        };
        assertThat(tester.test(cfg(at(), "m", null))).containsEntry("step", "NO_CHAT");
    }
}
