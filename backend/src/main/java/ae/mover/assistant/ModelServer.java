package ae.mover.assistant;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ae.mover.security.IntegrationSettingsService;
import ae.mover.security.IntegrationSettingsService.Assistant;

/**
 * The model server as the administrator has it (owner, 1 Jan 2027: «احط النموذج، يقبل أي شيء»; ADR-176). Whatever address, key
 * and model name are typed, this finds how that server is spoken to: the path of its chat (OpenAI, Ollama, Anthropic,
 * Responses), how it takes its key, which options it refuses, the name it gives the model and the shape of its answer. What
 * worked is remembered. Only the machine in the settings is ever contacted; its certificate is always verified.
 */
@Component
public class ModelServer {

    private static final int MAX_RESPONSE = 4 * 1024 * 1024;

    public enum Why { KEY, MODEL, BUSY, TOO_LONG, NO_CHAT, REFUSED, EMPTY, ERROR }

    /** The server answered, and what it answered is not a reply. */
    public static class Refused extends IOException {
        private static final long serialVersionUID = 1L;
        public final Why why;
        public final int status;

        Refused(Why why, int status, String message) {
            super(message);
            this.why = why;
            this.status = status;
        }
    }

    enum Kind { OPENAI, OLLAMA, ANTHROPIC, RESPONSES }

    record Target(URI uri, Kind kind) {
    }

    /** What worked with this server: the address, how the key is given, how many options were left out, the model's own name. */
    private record Known(Target target, int auth, int rung, String model) {
    }

    /** The address and the model name that answered. */
    public record Used(String url, String model) {
    }

    private final IntegrationSettingsService integration;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Known> known = new ConcurrentHashMap<>();

    public ModelServer(IntegrationSettingsService integration) {
        this.integration = integration;
    }

    // ---- what is asked from outside ----------------------------------------------------------------------------------

    /** {@code messages}: role and content. {@code object}: the answer should be one JSON object, when the server knows how. */
    public String ask(Assistant c, List<? extends Map<String, ?>> messages, boolean object, double temperature, Duration timeout)
            throws IOException, InterruptedException {
        Known k = known.get(id(c));
        if (k != null) {
            try {
                return tell(c, k.target, k, messages, object, temperature, timeout);
            } catch (Refused e) {
                if (e.why != Why.NO_CHAT && e.why != Why.KEY) {
                    throw e;
                }
                known.remove(id(c)); // the server behind the address has changed: looked for again
            }
        }
        IOException first = null;
        Refused closest = null;
        for (String origin : origins(c.baseUrl())) {
            if (!worthAsking(c, origin)) {
                continue;
            }
            try {
                for (Target t : targets(origin, c.baseUrl())) {
                    try {
                        return tell(c, t, null, messages, object, temperature, timeout);
                    } catch (Refused e) {
                        if (e.why != Why.NO_CHAT) {
                            throw e;
                        }
                        closest = closest == null ? e : closest;
                    }
                }
            } catch (Refused e) {
                throw e;
            } catch (java.net.http.HttpTimeoutException e) {
                if (!(e instanceof java.net.http.HttpConnectTimeoutException)) {
                    throw e; // it is there and slow: nothing else to look for
                }
                first = first == null ? e : first;
            } catch (IOException e) {
                // a certificate that is not accepted is the thing to say, whatever was tried before it
                if (certificate(e)) {
                    throw e;
                }
                first = first == null ? e : first;
            }
        }
        throw closest != null ? closest : first != null ? first : new java.net.ConnectException("no answer");
    }

    /** What the last answer came from; null before the first one. */
    public Used used(Assistant c) {
        Known k = known.get(id(c));
        return k == null ? null : new Used(k.target.uri().toString(), k.model);
    }

    /** Whether the server answers now: its list of models, or any other answer that is not a refusal of the key. */
    public boolean alive(Assistant c, Duration timeout) throws InterruptedException {
        for (String origin : origins(c.baseUrl())) {
            if (!worthAsking(c, origin)) {
                continue;
            }
            for (URI u : lists(origin, c.baseUrl())) {
                try {
                    int s = get(c, u, timeout).statusCode();
                    if (s == 404 || s == 405) {
                        continue;
                    }
                    return s < 500 && s != 401 && s != 403;
                } catch (IOException | IllegalArgumentException e) {
                    break; // the next origin
                }
            }
        }
        return known.containsKey(id(c)); // a server without a list that answered a question before
    }

    /** The models the server says it has; empty when it has no such list. */
    public List<String> models(Assistant c, Duration timeout) throws InterruptedException {
        for (String origin : origins(c.baseUrl())) {
            if (!worthAsking(c, origin)) {
                continue;
            }
            for (URI u : lists(origin, c.baseUrl())) {
                try {
                    HttpResponse<byte[]> r = get(c, u, timeout);
                    if (r.statusCode() != 200) {
                        continue;
                    }
                    JsonNode n = json.readTree(r.body());
                    Set<String> names = new LinkedHashSet<>();
                    for (JsonNode list : List.of(n.path("data"), n.path("models"), n)) {
                        if (list.isArray()) {
                            for (JsonNode m : list) {
                                String name = m.isTextual() ? m.asText() : m.path("id").asText(m.path("name").asText(m.path("model").asText("")));
                                if (!name.isBlank()) {
                                    names.add(name);
                                }
                            }
                        }
                    }
                    if (!names.isEmpty()) {
                        return List.copyOf(names);
                    }
                } catch (IOException | IllegalArgumentException e) {
                    break;
                }
            }
        }
        return List.of();
    }

    /** The machine in the address, whatever way the address was written; null when there is none. */
    public static String host(String baseUrl) {
        try {
            URI u = URI.create(origins(baseUrl).get(0));
            return u.getHost() == null ? null : u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The address as its certificate is looked at: one written without http:// or https:// is taken as https. */
    public static String withScheme(String baseUrl) {
        String a = tidy(baseUrl);
        return a.isEmpty() || a.contains("://") ? a : "https://" + a;
    }

    // ---- addresses ----------------------------------------------------------------------------------------------------

    private static final Pattern KNOWN_END = Pattern.compile("(?i)/(chat/completions|completions|messages|responses|models|embeddings|api/chat|api/generate|api/tags)$");

    private static String tidy(String s) {
        String a = s == null ? "" : s.strip().replaceAll("[\\s\"'`<>«»\\u200e\\u200f\\u202a-\\u202e]", "");
        int hash = a.indexOf('#');
        a = hash >= 0 ? a.substring(0, hash) : a;
        while (a.endsWith("/")) {
            a = a.substring(0, a.length() - 1);
        }
        return a;
    }

    static List<String> origins(String baseUrl) {
        String a = tidy(baseUrl);
        if (a.isEmpty()) {
            return List.of();
        }
        int s = a.indexOf("://");
        String scheme = s < 0 ? null : a.substring(0, s).toLowerCase(Locale.ROOT), rest = s < 0 ? a : a.substring(s + 3);
        int end = rest.length();
        for (char c : new char[] {'/', '?'}) {
            int i = rest.indexOf(c);
            end = i >= 0 ? Math.min(end, i) : end;
        }
        String at = rest.substring(0, end);
        Set<String> hosts = new LinkedHashSet<>(List.of(at));
        // this program runs in a container: «localhost» there is the container, and the machine has its own name
        if (at.matches("(?i)(localhost|127\\.0\\.0\\.1)(:\\d+)?")) {
            hosts.add(at.replaceFirst("(?i)localhost|127\\.0\\.0\\.1", "host.docker.internal"));
        }
        Set<String> out = new LinkedHashSet<>();
        for (String h : hosts) {
            // https is never given up for http; http may turn out to be https
            if (!"http".equals(scheme)) {
                out.add("https://" + h);
            }
            if (scheme == null || "http".equals(scheme)) {
                out.add("http://" + h);
            }
        }
        if ("http".equals(scheme)) {
            hosts.forEach(h -> out.add("https://" + h));
        }
        return List.copyOf(out);
    }

    /** The path after the machine, without the query. */
    private static String path(String baseUrl) {
        String a = tidy(baseUrl);
        int s = a.indexOf("://"), from = a.indexOf('/', s < 0 ? 0 : s + 3);
        if (from < 0) {
            return "";
        }
        int q = a.indexOf('?', from);
        String p = q < 0 ? a.substring(from) : a.substring(from, q);
        return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    private static String queryOf(String baseUrl) {
        String a = tidy(baseUrl);
        int q = a.indexOf('?');
        return q < 0 ? "" : a.substring(q);
    }

    static Collection<Target> targets(String origin, String baseUrl) {
        String p = path(baseUrl), q = queryOf(baseUrl), base = KNOWN_END.matcher(p).replaceFirst("");
        String root = base.replaceFirst("(?i)/(v\\d+|api)$", "");
        Map<String, Kind> all = new LinkedHashMap<>();
        String low = p.toLowerCase(Locale.ROOT);
        if (low.endsWith("/api/chat")) {
            all.put(p + q, Kind.OLLAMA);
        } else if (low.endsWith("/messages")) {
            all.put(p + q, Kind.ANTHROPIC);
        } else if (low.endsWith("/responses")) {
            all.put(p + q, Kind.RESPONSES);
        } else if (low.endsWith("/chat/completions")) {
            all.put(p + q, Kind.OPENAI);
        }
        if (!base.isEmpty()) {
            all.putIfAbsent(base + "/chat/completions" + q, Kind.OPENAI);
        }
        all.putIfAbsent(root + "/v1/chat/completions", Kind.OPENAI);
        all.putIfAbsent(root + "/api/chat", Kind.OLLAMA);
        all.putIfAbsent(root + "/api/chat/completions", Kind.OPENAI);
        all.putIfAbsent(root + "/chat/completions", Kind.OPENAI);
        all.putIfAbsent(root + "/v1/messages", Kind.ANTHROPIC);
        all.putIfAbsent(root + "/v1/responses", Kind.RESPONSES);
        if (!root.isEmpty()) {
            all.putIfAbsent("/v1/chat/completions", Kind.OPENAI);
        }
        if (!p.isEmpty() && p.equals(base)) {
            all.putIfAbsent(p + q, Kind.OPENAI); // the address is itself the chat's
        }
        List<Target> out = new ArrayList<>();
        all.forEach((u, k) -> out.add(new Target(URI.create(origin + u), k)));
        return out;
    }

    private static List<URI> lists(String origin, String baseUrl) {
        String q = queryOf(baseUrl), base = KNOWN_END.matcher(path(baseUrl)).replaceFirst(""), root = base.replaceFirst("(?i)/(v\\d+|api)$", "");
        Set<String> out = new LinkedHashSet<>();
        if (!base.isEmpty()) {
            out.add(base + "/models" + q);
        }
        out.add(root + "/v1/models");
        out.add(root + "/api/tags");
        out.add(root + "/models");
        return out.stream().map(u -> URI.create(origin + u)).toList();
    }

    // ---- one question to one address ------------------------------------------------------------------------------------

    private static final Pattern NO_MODEL = Pattern.compile("(?is)model.{0,200}(not found|does not exist|not exist|not loaded|no such|unknown|not available|try pulling|invalid|not supported)|(unknown|invalid|no such|no) model|model_not_found");
    private static final Pattern TOO_LONG = Pattern.compile("(?i)context.?(length|window|size)|maximum.{0,30}(tokens|length)|too many tokens|too long|exceed.{0,40}(token|context)");
    private static final Pattern OPTION = Pattern.compile("(?i)template|system|temperature|response_format|unsupported|not support|stream|unknown field|extra inputs");

    /** The rungs: everything; without the JSON mode; the model and the words alone; and the rules inside the question. */
    private static final int LAST = 3;

    private String tell(Assistant c, Target t, Known k, List<? extends Map<String, ?>> messages, boolean object, double temperature, Duration timeout)
            throws IOException, InterruptedException {
        String model = k != null ? k.model : text(c.model());
        boolean looked = false;
        if (model == null) {
            looked = true;
            model = pick(null, models(c, Duration.ofSeconds(8)));
        }
        List<Map<String, String>> keys = keys(c, t.kind);
        int auth = k == null ? 0 : Math.min(k.auth, keys.size() - 1), rung = k == null ? 0 : k.rung;
        while (true) {
            if (rung == 0 && !object) {
                rung = 1; // without the JSON mode there is nothing to leave out on the first rung
            }
            HttpResponse<byte[]> r = send(HttpRequest.newBuilder(t.uri).timeout(timeout).header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream"), keys.get(auth),
                    json.writeValueAsBytes(body(t.kind, model == null ? "default" : model, messages, temperature, rung)));
            int s = r.statusCode();
            if (r.body().length > MAX_RESPONSE) {
                throw new Refused(Why.ERROR, s, "response too large");
            }
            String raw = new String(r.body(), StandardCharsets.UTF_8).strip();
            boolean error = s != 200 && s != 201;
            if (!error) {
                Parsed p = parse(raw);
                if (!p.error) {
                    if (!p.reply) {
                        throw new Refused(Why.NO_CHAT, s, "not a chat answer");
                    }
                    known.put(id(c), new Known(t, auth, rung, model));
                    String a = clean(p.text);
                    if (a.isEmpty() && "stop".equalsIgnoreCase(p.finish)) {
                        a = clean(p.reasoning); // finished, and the server filed the whole answer under its reasoning
                    }
                    if (a.isEmpty()) {
                        throw new Refused(Why.EMPTY, s, "empty answer");
                    }
                    return a;
                }
                s = 400; // a gateway that answers 200 with an error inside
            }
            String said = raw.length() > 4096 ? raw.substring(0, 4096) : raw;
            if (s == 401 || s == 403) {
                if (auth + 1 < keys.size()) {
                    auth++;
                    continue;
                }
                throw new Refused(Why.KEY, s, "the key was refused: " + s);
            }
            if (s == 429 || s == 503) {
                throw new Refused(Why.BUSY, s, "busy: " + s);
            }
            if (s == 413 || TOO_LONG.matcher(said).find()) {
                throw new Refused(Why.TOO_LONG, s, "too long: " + s);
            }
            if (s < 500 && NO_MODEL.matcher(said).find()) {
                String other = looked ? null : pick(model, models(c, Duration.ofSeconds(8)));
                looked = true;
                if (other != null && !other.equals(model)) {
                    model = other;
                    continue;
                }
                if (s == 404 || rung == LAST) {
                    throw new Refused(Why.MODEL, s, "the model is not on the server: " + s);
                }
            }
            if (s == 404 || s == 405 || s == 501) {
                throw new Refused(Why.NO_CHAT, s, "no chat at this address: " + s);
            }
            if (rung < LAST && (s == 400 || s == 415 || s == 422 || s == 500 && OPTION.matcher(said).find())) {
                rung++;
                continue;
            }
            throw new Refused(s < 500 ? Why.REFUSED : Why.ERROR, s, "model server answered " + s);
        }
    }

    private Map<String, Object> body(Kind kind, String model, List<? extends Map<String, ?>> messages, double temperature, int rung) {
        List<Map<String, Object>> words = new ArrayList<>();
        StringBuilder rules = new StringBuilder();
        boolean apart = kind == Kind.ANTHROPIC;
        for (Map<String, ?> m : messages) {
            if ("system".equals(m.get("role")) && (apart || rung == LAST)) {
                rules.append(rules.isEmpty() ? "" : "\n\n").append(m.get("content"));
            } else {
                words.add(new LinkedHashMap<>(m));
            }
        }
        if (!apart && !rules.isEmpty() && !words.isEmpty()) {
            words.get(0).put("content", rules + "\n\n" + words.get(0).get("content"));
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("model", model);
        if (apart) {
            req.put("max_tokens", 4096);
            if (!rules.isEmpty()) {
                req.put("system", rules.toString());
            }
        }
        if (kind == Kind.OLLAMA) {
            req.put("stream", false); // it streams unless told
            if (rung < 2) {
                req.put("options", Map.of("temperature", temperature));
            }
            if (rung == 0) {
                req.put("format", "json");
            }
        } else if (rung < 2) {
            req.put("temperature", temperature);
            req.put("stream", false);
            if (rung == 0 && kind == Kind.OPENAI) {
                req.put("response_format", Map.of("type", "json_object"));
            }
        }
        req.put(kind == Kind.RESPONSES ? "input" : "messages", words);
        return req;
    }

    /** The ways a server may take its key, the usual one first. */
    private static List<Map<String, String>> keys(Assistant c, Kind kind) {
        String key = text(c.apiKey());
        Map<String, String> version = kind == Kind.ANTHROPIC ? Map.of("anthropic-version", "2023-06-01") : Map.of();
        if (key == null) {
            return List.of(version);
        }
        key = key.replaceFirst("(?i)^(authorization:\\s*)?bearer\\s+", "");
        List<Map<String, String>> out = new ArrayList<>();
        out.add(Map.of("Authorization", "Bearer " + key));
        out.add(Map.of("x-api-key", key, "api-key", key));
        if (key.contains(":")) {
            out.add(Map.of("Authorization", "Basic " + Base64.getEncoder().encodeToString(key.getBytes(StandardCharsets.UTF_8))));
        }
        return out.stream().map(m -> {
            Map<String, String> all = new LinkedHashMap<>(version);
            all.putAll(m);
            return all;
        }).toList();
    }

    private HttpResponse<byte[]> get(Assistant c, URI u, Duration timeout) throws IOException, InterruptedException {
        HttpResponse<byte[]> r = null;
        for (Map<String, String> key : keys(c, Kind.OPENAI)) {
            r = send(HttpRequest.newBuilder(u).timeout(timeout).header("Accept", "application/json"), key, null);
            if (r.statusCode() != 401 && r.statusCode() != 403) {
                break;
            }
        }
        return r;
    }

    /** One request. HTTP/1.1: several model servers lose the question when the client offers them HTTP/2 over plain http. */
    private HttpResponse<byte[]> send(HttpRequest.Builder b, Map<String, String> headers, byte[] body) throws IOException, InterruptedException {
        b.version(HttpClient.Version.HTTP_1_1);
        try {
            headers.forEach(b::header);
        } catch (IllegalArgumentException e) {
            throw new Refused(Why.KEY, 0, "the key has characters no server accepts");
        }
        HttpRequest req = (body == null ? b.GET() : b.POST(HttpRequest.BodyPublishers.ofByteArray(body))).build();
        HttpResponse<byte[]> r = integration.modelHttp().send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() >= 301 && r.statusCode() <= 308 && r.headers().firstValue("Location").isPresent()) {
            URI to = req.uri().resolve(r.headers().firstValue("Location").get());
            boolean safe = "https".equalsIgnoreCase(to.getScheme()) || "http".equalsIgnoreCase(req.uri().getScheme());
            if (safe && req.uri().getHost().equalsIgnoreCase(to.getHost())) { // the same machine only, never from https to http
                HttpRequest.Builder again = HttpRequest.newBuilder(to).timeout(req.timeout().orElse(Duration.ofSeconds(60))).version(HttpClient.Version.HTTP_1_1);
                req.headers().map().forEach((n, v) -> v.forEach(x -> again.header(n, x)));
                r = integration.modelHttp().send((body == null ? again.GET() : again.POST(HttpRequest.BodyPublishers.ofByteArray(body))).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
            }
            if (r.statusCode() >= 301 && r.statusCode() <= 308) {
                throw new Refused(Why.NO_CHAT, r.statusCode(), "redirected");
            }
        }
        // a plain question to a server that speaks https
        if (r.statusCode() == 400 && "http".equals(req.uri().getScheme())
                && new String(r.body(), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).matches("(?s).*(http request to an https|plain http request).*")) {
            throw new IOException("the server speaks https");
        }
        return r;
    }

    /** Until when what was learnt of an address tried as https without being told so is believed, and what it was. */
    private record Tls(boolean spoken, java.time.Instant until) {
    }

    private final Map<String, Tls> tls = new ConcurrentHashMap<>();

    /**
     * An https address nobody wrote is looked at for a moment first: a server that speaks plain http may leave a https greeting
     * unanswered for as long as the question itself is allowed to take.
     */
    private boolean worthAsking(Assistant c, String origin) throws InterruptedException {
        if (!origin.startsWith("https://") || tidy(c.baseUrl()).toLowerCase(Locale.ROOT).startsWith("https://")) {
            return true;
        }
        Tls t = tls.get(origin);
        if (t == null || java.time.Instant.now().isAfter(t.until)) {
            boolean spoken;
            try {
                integration.modelHttp().send(HttpRequest.newBuilder(URI.create(origin + "/")).version(HttpClient.Version.HTTP_1_1)
                        .timeout(Duration.ofSeconds(4)).GET().build(), HttpResponse.BodyHandlers.discarding());
                spoken = true;
            } catch (IOException | IllegalArgumentException e) {
                spoken = certificate(e);
            }
            t = new Tls(spoken, java.time.Instant.now().plusSeconds(300));
            tls.put(origin, t);
        }
        return t.spoken;
    }

    // ---- the model's name -----------------------------------------------------------------------------------------------

    private static final Pattern NOT_CHAT = Pattern.compile("(?i)embed|rerank|whisper|bge-|tts|clip|stable-diffusion");

    /** Whether a model of this name holds a conversation: one that only measures, hears or draws does not. */
    static boolean chats(String name) {
        return !NOT_CHAT.matcher(name).find();
    }

    /** The server's own name for the model that was typed; the only model it has; the first one when none was typed. Null: no such model. */
    static String pick(String wanted, List<String> names) {
        List<String> chat = names.stream().filter(ModelServer::chats).toList();
        if (wanted == null) {
            return chat.isEmpty() ? null : chat.get(0);
        }
        if (names.contains(wanted)) {
            return wanted;
        }
        String w = bare(wanted);
        for (String n : names) {
            if (n.equalsIgnoreCase(wanted) || n.equalsIgnoreCase(wanted + ":latest") || bare(n).equals(w)) {
                return n;
            }
        }
        for (String n : chat) {
            if (n.toLowerCase(Locale.ROOT).startsWith(wanted.toLowerCase(Locale.ROOT) + ":")) {
                return n;
            }
        }
        List<String> near = w.isEmpty() ? List.of() : chat.stream().filter(n -> bare(n).startsWith(w)).toList();
        return near.size() == 1 ? near.get(0) : chat.size() == 1 ? chat.get(0) : null;
    }

    private static String bare(String name) {
        return name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    // ---- the answer ------------------------------------------------------------------------------------------------------

    private record Parsed(boolean reply, boolean error, String text, String reasoning, String finish) {
    }

    private Parsed parse(String raw) {
        List<JsonNode> parts = new ArrayList<>();
        try {
            parts.add(json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(raw));
        } catch (IOException e) {
            // answered piece by piece although it was not asked to: lines of «data: {…}», or an object a line
            for (String line : raw.split("\n")) {
                String l = line.strip();
                l = l.startsWith("data:") ? l.substring(5).strip() : l;
                if (l.startsWith("{")) {
                    try {
                        parts.add(json.readTree(l));
                    } catch (IOException x) {
                        // a cut line
                    }
                }
            }
        }
        boolean reply = false, error = false;
        String finish = null;
        StringBuilder text = new StringBuilder(), reasoning = new StringBuilder();
        for (JsonNode part : parts) {
            JsonNode n = part != null && part.isArray() && !part.isEmpty() ? part.get(0) : part;
            if (n == null || !n.isObject()) {
                continue;
            }
            if (n.hasNonNull("error") && !n.hasNonNull("choices")) {
                error = true;
                continue;
            }
            JsonNode ch = n.path("choices").path(0), msg = ch.has("message") ? ch.path("message") : ch.has("delta") ? ch.path("delta") : n.path("message");
            reply |= n.path("choices").isArray() || n.path("message").isObject();
            List<JsonNode> said = new ArrayList<>(List.of(msg.path("content"), ch.path("text")));
            if (!n.has("choices") && !n.path("message").isObject()) {
                said.addAll(List.of(n.path("response"), n.path("generated_text"), n.path("text"), n.path("answer"), n.path("delta").path("text"), n.path("content")));
                n.path("output").forEach(o -> said.add(o.path("content")));
                if (n.path("output").isTextual()) {
                    said.add(n.path("output"));
                }
            }
            for (JsonNode s : said) {
                reply |= s.isTextual() || s.isArray() && !s.isEmpty();
                text.append(flat(s));
            }
            for (String f : List.of("reasoning_content", "reasoning", "thinking")) {
                if (msg.path(f).isTextual()) {
                    reasoning.append(msg.path(f).asText());
                    break;
                }
            }
            String end = ch.path("finish_reason").asText(n.path("done_reason").asText(""));
            finish = end.isBlank() || "null".equals(end) ? finish : end;
        }
        return new Parsed(reply, error && !reply, text.toString(), reasoning.toString(), finish);
    }

    private static String flat(JsonNode content) {
        if (content.isTextual()) {
            return content.asText();
        }
        StringBuilder b = new StringBuilder();
        if (content.isArray()) {
            content.forEach(p -> b.append(p.isTextual() ? p.asText() : p.path("text").isTextual() ? p.path("text").asText() : ""));
        }
        return b.toString();
    }

    /** The answer without the model's own thinking and its markers. */
    static String clean(String answer) {
        String a = answer.replaceAll("(?is)<(think|thinking|reasoning|thought)>.*?</\\1>", "");
        int last = a.lastIndexOf("<|message|>");
        a = last >= 0 ? a.substring(last + 11) : a;
        java.util.regex.Matcher end = Pattern.compile("(?is)^.*</(think|thinking|reasoning|thought)>").matcher(a);
        a = end.find() ? a.substring(end.end()) : a;
        return a.replaceAll("(?is)<(think|thinking|reasoning|thought)>.*$", "").replaceAll("<\\|[a-z_]{2,30}\\|>", "").strip();
    }

    // ---- small things ----------------------------------------------------------------------------------------------------

    /** A certificate that is not accepted, as against a server that does not speak TLS at all. */
    public static boolean certificate(Throwable e) {
        for (Throwable x = e; x != null; x = x.getCause()) {
            if (x instanceof java.security.cert.CertificateException || x instanceof java.security.cert.CertPathValidatorException
                    || x instanceof java.security.cert.CertPathBuilderException) {
                return true;
            }
        }
        return false;
    }

    private static String id(Assistant c) {
        return tidy(c.baseUrl()) + "\n" + text(c.model()) + "\n" + (c.apiKey() == null ? 0 : c.apiKey().hashCode());
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
