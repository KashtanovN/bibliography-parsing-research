package ru.ssau.bibliography.research;

import static org.junit.jupiter.api.Assertions.*;
import static ru.ssau.bibliography.research.HybridTestSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ru.ssau.bibliography.research.ResearchDataset.ParserInput;

class HybridCitationParserTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private record MockResponse(int status, String body) {}

  private record ParseOutcome(
      CitationParser.ParsedCitation parsed, Exception error, boolean interrupted) {}

  private HttpServer server;
  private URI url;
  private final AtomicReference<String> lastChatRequest = new AtomicReference<>();
  private final Map<String, AtomicReference<MockResponse>> responses = new ConcurrentHashMap<>();
  private final Set<String> registered = ConcurrentHashMap.newKeySet();

  private void ensureServer() throws Exception {
    if (server != null) return;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    server.start();
  }

  @AfterEach
  void stop() {
    if (server != null) server.stop(0);
  }

  private void respond(String path, int status, String body) throws Exception {
    ensureServer();
    responses.computeIfAbsent(path, key -> new AtomicReference<>()).set(new MockResponse(status, body));
    if (!registered.add(path)) return;
    server.createContext(
        path,
        exchange -> {
          byte[] request = exchange.getRequestBody().readAllBytes();
          if (path.equals("/api/chat")) lastChatRequest.set(new String(request, StandardCharsets.UTF_8));
          MockResponse response = responses.get(path).get();
          byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
          exchange.sendResponseHeaders(response.status(), bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
  }

  private HybridCitationParser parser() throws Exception {
    ensureServer();
    return new HybridCitationParser(url, MODEL, Duration.ofSeconds(5));
  }

  private static JsonNode decision(JsonNode trace, ReferenceField field) {
    for (JsonNode item : trace.path("fieldDecisions")) {
      if (field.name().equals(item.path("field").asText())) return item;
    }
    throw new AssertionError("Нет решения для " + field);
  }

  private static void assertRequestShape(
      ObjectNode request,
      Map<String, Object> config,
      String rawCitation,
      Map<ReferenceField, String> ruleFields)
      throws Exception {
    assertEquals(MODEL, request.path("model").asText());
    assertFalse(request.path("stream").asBoolean());
    assertFalse(request.path("think").asBoolean());
    JsonNode format = request.path("format");
    assertEquals("object", format.path("type").asText());
    assertFalse(format.path("additionalProperties").asBoolean());
    assertEquals(ReferenceField.values().length, format.path("required").size());
    assertEquals(ReferenceField.values().length, format.path("properties").size());
    for (ReferenceField field : ReferenceField.values()) {
      assertTrue(format.path("required").toString().contains("\"" + field.name() + "\""));
      assertTrue(format.path("properties").has(field.name()));
      JsonNode types = format.path("properties").path(field.name()).path("type");
      assertEquals(2, types.size());
      assertEquals("string", types.get(0).asText());
      assertEquals("null", types.get(1).asText());
    }
    JsonNode options = request.path("options");
    assertEquals(0, options.path("temperature").asInt());
    assertEquals(42, options.path("seed").asInt());
    assertEquals(8192, options.path("num_ctx").asInt());
    assertEquals(2048, options.path("num_predict").asInt());

    JsonNode messages = request.path("messages");
    assertEquals(2, messages.size());
    assertEquals("system", messages.get(0).path("role").asText());
    assertEquals("user", messages.get(1).path("role").asText());
    String system = messages.get(0).path("content").asText();
    assertTrue(system.startsWith((String) config.get("systemPrompt")));
    assertTrue(system.contains("Ты проверяешь и уточняешь предварительные"));

    JsonNode user = JSON.readTree(messages.get(1).path("content").asText());
    assertEquals(2, user.size());
    assertEquals(rawCitation, user.path("rawCitation").asText());
    JsonNode requestedRules = user.path("ruleFields");
    assertEquals(ReferenceField.values().length, requestedRules.size());
    for (ReferenceField field : ReferenceField.values()) {
      assertTrue(requestedRules.has(field.name()), field.name());
      JsonNode actual = requestedRules.get(field.name());
      String expected = ruleFields.get(field);
      if (expected == null) assertTrue(actual.isNull(), field.name());
      else assertEquals(expected, actual.asText(), field.name());
    }
  }

  @Test
  void buildsRequestPayloadWithoutNetworkUsingRuleFieldsFromRulesParser() throws Exception {
    var parser = new HybridCitationParser(URI.create(ENDPOINT), MODEL, Duration.ofSeconds(5));
    var input = new ParserInput("private-id", JOURNAL);
    Map<ReferenceField, String> ruleFields = new RulesCitationParser().parse(input).fields();
    Method requestMethod =
        HybridCitationParser.class.getDeclaredMethod(
            "request", ParserInput.class, Map.class);
    requestMethod.setAccessible(true);
    ObjectNode request = (ObjectNode) requestMethod.invoke(parser, input, ruleFields);
    assertRequestShape(request, parser.configuration(), JOURNAL, ruleFields);
    String serialized = JSON.writeValueAsString(request);
    assertFalse(serialized.contains("private-id"));
    assertFalse(serialized.contains("expectedFields"));
    assertFalse(serialized.contains("expectedCitation"));
  }

  @Test
  void sendsFullHybridRequestAndMergesWithTrace() throws Exception {
    ObjectNode model =
        modelFields(
            ReferenceField.AUTHORS,
            "Иванов И. И.",
            ReferenceField.TITLE,
            "Методы анализа",
            ReferenceField.CONTAINER_TITLE,
            "Научный журнал",
            ReferenceField.YEAR,
            "2021",
            ReferenceField.VOLUME,
            "9",
            ReferenceField.ISSUE,
            "78",
            ReferenceField.PAGES,
            "9–78",
            ReferenceField.DOCUMENT_TYPE,
            "Журнальная статья",
            ReferenceField.PUBLISHER,
            "Наука");
    String response = chatResponse(MODEL, model);
    respond("/api/chat", 200, response);

    var parser = parser();
    var parsed = parser.parse(new ParserInput("private-id", JOURNAL));

    JsonNode request = JSON.readTree(lastChatRequest.get());
    Map<String, Object> config = parser.configuration();
    Map<ReferenceField, String> ruleFields =
        new RulesCitationParser().parse(new ParserInput("private-id", JOURNAL)).fields();
    assertRequestShape((ObjectNode) request, config, JOURNAL, ruleFields);
    assertNotEquals(
        new OllamaCitationParser(url, MODEL, Duration.ofSeconds(5))
            .configuration()
            .get("systemPrompt"),
        config.get("systemPrompt"));
    assertEquals(
        JSON.valueToTree(config.get("schema")),
        JSON.valueToTree(
            new OllamaCitationParser(url, MODEL, Duration.ofSeconds(5))
                .configuration()
                .get("schema")));
    assertEquals("hybrid", parser.name());
    assertEquals("hybrid-rules-llm-v1", config.get("promptVersion"));
    assertEquals("hybrid-merge-v1", config.get("mergePolicyVersion"));
    assertEquals("rules-v1", config.get("rulesVersion"));
    assertEquals("hybrid-trace-v1", config.get("traceVersion"));
    assertEquals("ollama-json-v1", config.get("adapterVersion"));
    assertNotEquals(OllamaCitationParser.PROMPT_VERSION, config.get("promptVersion"));
    assertEquals(
        Map.of(
            "temperature", 0,
            "seed", 42,
            "think", false,
            "numCtx", 8192,
            "numPredict", 2048),
        config.get("settings"));

    JsonNode messages = request.path("messages");
    JsonNode user = JSON.readTree(messages.get(1).path("content").asText());
    JsonNode requestedRules = user.path("ruleFields");
    assertEquals("Иванов И. И.", requestedRules.path("AUTHORS").asText());
    assertEquals("Методы анализа", requestedRules.path("TITLE").asText());
    assertEquals("Научный журнал", requestedRules.path("CONTAINER_TITLE").asText());
    assertEquals("9 (78)", requestedRules.path("ISSUE").asText());
    assertEquals("2", requestedRules.path("VOLUME").asText());
    assertEquals("10–20", requestedRules.path("PAGES").asText());
    assertEquals("2021", requestedRules.path("YEAR").asText());
    assertTrue(requestedRules.path("EDITION").isNull());
    assertFalse(lastChatRequest.get().contains("private-id"));
    assertFalse(lastChatRequest.get().contains("expectedFields"));
    assertFalse(lastChatRequest.get().contains("expectedCitation"));

    assertEquals("9 (78)", parsed.fields().get(ReferenceField.ISSUE));
    assertEquals("2", parsed.fields().get(ReferenceField.VOLUME));
    assertEquals("10–20", parsed.fields().get(ReferenceField.PAGES));
    assertEquals("2021", parsed.fields().get(ReferenceField.YEAR));
    assertEquals("Методы анализа", parsed.fields().get(ReferenceField.TITLE));
    assertEquals("Научный журнал", parsed.fields().get(ReferenceField.CONTAINER_TITLE));
    assertEquals("Иванов И. И.", parsed.fields().get(ReferenceField.AUTHORS));
    assertFalse(parsed.fields().containsKey(ReferenceField.PUBLISHER));
    assertEquals("Указатель страниц", parsed.fields().get(ReferenceField.PAGE_MEANING));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("hybrid: правила -> Qwen")));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("hybrid-manual: ISSUE")));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("hybrid-manual: VOLUME")));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.contains("hybrid-manual: PUBLISHER")));

    JsonNode trace = JSON.readTree(parsed.rawResponse());
    assertEquals("hybrid-trace-v1", trace.path("traceVersion").asText());
    assertEquals("hybrid-rules-llm-v1", trace.path("promptVersion").asText());
    assertEquals("hybrid-merge-v1", trace.path("mergePolicyVersion").asText());
    assertEquals("rules-v1", trace.path("rulesVersion").asText());
    assertEquals("MODEL_SUCCESS", trace.path("status").asText());
    assertEquals(JOURNAL, trace.path("rawCitation").asText());
    assertEquals("9 (78)", trace.path("ruleFields").path("ISSUE").asText());
    assertEquals("78", trace.path("modelFields").path("ISSUE").asText());
    assertEquals(response, trace.path("llmRawResponse").asText());
    assertTrue(trace.has("llmError"));
    assertTrue(trace.path("llmError").isNull());
    assertEquals(ReferenceField.values().length, trace.path("fieldDecisions").size());
    assertEquals("RULE_KEPT_UNCONFIRMED_MODEL", decision(trace, ReferenceField.ISSUE).path("action").asText());
    assertEquals("9 (78)", decision(trace, ReferenceField.ISSUE).path("finalValue").asText());
    assertEquals("RULE_KEPT_UNCONFIRMED_MODEL", decision(trace, ReferenceField.VOLUME).path("action").asText());
    assertEquals("MODEL_ADDED_UNCONFIRMED", decision(trace, ReferenceField.PUBLISHER).path("action").asText());
    assertEquals("", decision(trace, ReferenceField.PUBLISHER).path("finalValue").asText());
    assertEquals(JSON.valueToTree(parsed.fields()), trace.path("finalFields"));
    assertEquals("Наука", trace.path("modelFields").path("PUBLISHER").asText());
  }

  @Test
  void rejectsForeignRoleAndUnconfirmedPredictionsInTrace() throws Exception {
    ObjectNode model =
        modelFields(
            ReferenceField.AUTHORS,
            "Петров П. П.",
            ReferenceField.TITLE,
            "Научный журнал",
            ReferenceField.CONTAINER_TITLE,
            "Другой журнал",
            ReferenceField.PUBLISHER,
            "Наука",
            ReferenceField.DOCUMENT_TYPE,
            "Книга");
    respond("/api/chat", 200, chatResponse(MODEL, model));

    var parsed = parser().parse(new ParserInput("fixture", JOURNAL));
    assertEquals("Иванов И. И.", parsed.fields().get(ReferenceField.AUTHORS));
    assertEquals("Методы анализа", parsed.fields().get(ReferenceField.TITLE));
    assertEquals("Научный журнал", parsed.fields().get(ReferenceField.CONTAINER_TITLE));
    assertEquals("Журнальная статья", parsed.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertFalse(parsed.fields().containsKey(ReferenceField.PUBLISHER));

    JsonNode trace = JSON.readTree(parsed.rawResponse());
    assertEquals("MODEL_SUCCESS", trace.path("status").asText());
    assertEquals("RULE_KEPT_MODEL_UNCONFIRMED", decision(trace, ReferenceField.TITLE).path("action").asText());
    assertEquals("RULE_KEPT_MODEL_UNCONFIRMED", decision(trace, ReferenceField.AUTHORS).path("action").asText());
    assertEquals("RULE_KEPT_MODEL_UNCONFIRMED", decision(trace, ReferenceField.CONTAINER_TITLE).path("action").asText());
    assertEquals("RULE_KEPT_MODEL_UNCONFIRMED", decision(trace, ReferenceField.DOCUMENT_TYPE).path("action").asText());
    assertEquals("MODEL_ADDED_UNCONFIRMED", decision(trace, ReferenceField.PUBLISHER).path("action").asText());
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.startsWith("hybrid-manual: TITLE")));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.startsWith("hybrid-manual: AUTHORS")));
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.startsWith("hybrid-manual: PUBLISHER")));
  }

  @Test
  void fallsBackOnHttpErrorsMalformedAndTruncatedResponses() throws Exception {
    var parser = parser();
    var input = new ParserInput("fixture", JOURNAL);
    var ruleCitation = new RulesCitationParser().parse(input);

    respond("/api/chat", 503, "busy");
    var httpError = parser.parse(input);
    assertEquals(ruleCitation.fields(), httpError.fields());
    assertTrue(httpError.warnings().stream().anyMatch(w -> w.startsWith("hybrid-fallback:")));
    JsonNode httpTrace = JSON.readTree(httpError.rawResponse());
    assertEquals("MODEL_FALLBACK", httpTrace.path("status").asText());
    assertEquals("busy", httpTrace.path("llmRawResponse").asText());
    assertTrue(httpTrace.path("llmError").asText().contains("503"));
    assertEquals(0, httpTrace.path("modelFields").size());
    assertEquals(ReferenceField.values().length, httpTrace.path("fieldDecisions").size());
    for (JsonNode item : httpTrace.path("fieldDecisions")) {
      assertEquals("FALLBACK_RULE", item.path("action").asText());
    }
    assertEquals(JSON.valueToTree(ruleCitation.fields()), httpTrace.path("finalFields"));

    String malformed = "{\"done\":true,\"message\":{\"content\":\"```json {} ```\"}}";
    respond("/api/chat", 200, malformed);
    var invalidJson = parser.parse(input);
    assertEquals(ruleCitation.fields(), invalidJson.fields());
    assertTrue(invalidJson.warnings().stream().anyMatch(w -> w.startsWith("hybrid-fallback:")));
    JsonNode invalidTrace = JSON.readTree(invalidJson.rawResponse());
    assertEquals("MODEL_FALLBACK", invalidTrace.path("status").asText());
    assertEquals(malformed, invalidTrace.path("llmRawResponse").asText());
    assertTrue(invalidTrace.path("llmError").asText().contains("Некорректный JSON Ollama"));

    String truncated = "{\"done\":false,\"message\":{\"content\":\"{}\"}}";
    respond("/api/chat", 200, truncated);
    var unfinished = parser.parse(input);
    assertEquals(ruleCitation.fields(), unfinished.fields());
    JsonNode unfinishedTrace = JSON.readTree(unfinished.rawResponse());
    assertEquals("MODEL_FALLBACK", unfinishedTrace.path("status").asText());
    assertEquals(truncated, unfinishedTrace.path("llmRawResponse").asText());
    assertTrue(unfinishedTrace.path("llmError").asText().contains("Некорректный JSON Ollama"));
  }

  @Test
  void fallsBackWhenEndpointIsUnreachable() throws Exception {
    var parser = new HybridCitationParser(URI.create("http://127.0.0.1:1"), MODEL, Duration.ofSeconds(2));
    var input = new ParserInput("fixture", JOURNAL);
    var ruleCitation = new RulesCitationParser().parse(input);
    var parsed = parser.parse(input);
    assertEquals(ruleCitation.fields(), parsed.fields());
    assertTrue(parsed.warnings().stream().anyMatch(w -> w.startsWith("hybrid-fallback:")));
    JsonNode trace = JSON.readTree(parsed.rawResponse());
    assertEquals("MODEL_FALLBACK", trace.path("status").asText());
    assertFalse(trace.path("llmError").asText().isBlank());
    assertTrue(trace.path("llmRawResponse").isNull());
    assertEquals(ReferenceField.values().length, trace.path("fieldDecisions").size());
    for (JsonNode item : trace.path("fieldDecisions")) {
      assertEquals("FALLBACK_RULE", item.path("action").asText());
    }
    assertEquals(JSON.valueToTree(ruleCitation.fields()), trace.path("finalFields"));
  }

  @Test
  void rethrowsInterruptedExceptionWithoutFallbackWhenThreadAlreadyInterrupted() throws Exception {
    var parser = new HybridCitationParser(URI.create("http://127.0.0.1:1"), MODEL, Duration.ofSeconds(2));
    Thread.currentThread().interrupt();
    try {
      assertThrows(InterruptedException.class, () -> parser.parse(new ParserInput("fixture", JOURNAL)));
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void propagatesInterruptedExceptionAndPreservesInterruptFlag() throws Exception {
    ensureServer();
    CountDownLatch arrived = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    server.createContext(
        "/api/chat",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          arrived.countDown();
          try {
            release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
          byte[] bytes =
              chatResponse(MODEL, modelFields(ReferenceField.TITLE, "Методы анализа"))
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });

    var parser = parser();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    AtomicReference<Thread> worker = new AtomicReference<>();
    try {
      Future<ParseOutcome> future =
          pool.submit(
              () -> {
                Thread current = Thread.currentThread();
                worker.set(current);
                try {
                  var parsed = parser.parse(new ParserInput("fixture", JOURNAL));
                  return new ParseOutcome(parsed, null, current.isInterrupted());
                } catch (InterruptedException e) {
                  return new ParseOutcome(null, e, current.isInterrupted());
                }
              });
      assertTrue(arrived.await(5, TimeUnit.SECONDS));
      worker.get().interrupt();
      release.countDown();
      ParseOutcome outcome = future.get(10, TimeUnit.SECONDS);
      assertNull(outcome.parsed());
      assertInstanceOf(InterruptedException.class, outcome.error());
      assertTrue(outcome.interrupted());
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void collectsOllamaMetadataForHybrid() throws Exception {
    respond("/api/version", 200, "{\"version\":\"1.4.0\"}");
    respond(
        "/api/tags",
        200,
        "{\"models\":[{\"name\":\"qwen3:8b\",\"digest\":\"sha256:test\",\"details\":{\"quantization_level\":\"Q4_K_M\"}}]}");
    Map<String, Object> metadata = parser().serverMetadata();
    assertEquals("1.4.0", metadata.get("ollamaVersion"));
    assertEquals("sha256:test", metadata.get("modelDigest"));
    assertNotNull(metadata.get("modelDetails"));
  }

  @Test
  void rejectsBlankModelName() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new HybridCitationParser(URI.create(ENDPOINT), " ", Duration.ofSeconds(1)));
  }
}
