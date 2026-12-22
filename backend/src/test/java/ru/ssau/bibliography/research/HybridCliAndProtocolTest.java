package ru.ssau.bibliography.research;

import static org.junit.jupiter.api.Assertions.*;
import static ru.ssau.bibliography.research.HybridTestSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.ssau.bibliography.research.ResearchDataset.Split;

class HybridCliAndProtocolTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path directory;

  private Path docs() {
    return Path.of("../docs").toAbsolutePath().normalize();
  }

  private Path freeze(Path dev, Path dataset, Path output) throws Exception {
    ExperimentProtocol.run(
        new String[] {
          "--freeze-experiment=" + dev,
          "--dataset=" + dataset,
          "--protocol-output=" + output,
          "--policy-directory=" + docs()
        });
    return output;
  }

  @SuppressWarnings("unchecked")
  private static List<String> dispatchedMethods(String method) throws Exception {
    Method methodsMethod =
        ParseReferencesCommand.class.getDeclaredMethod("methods", Map.class, Duration.class);
    methodsMethod.setAccessible(true);
    List<CitationParser> parsers;
    try {
      parsers =
          (List<CitationParser>)
              methodsMethod.invoke(null, Map.of("method", method), Duration.ofSeconds(1));
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof RuntimeException runtime) throw runtime;
      if (e.getCause() instanceof Error error) throw error;
      throw e;
    }
    return parsers.stream().map(CitationParser::name).toList();
  }

  @Test
  void syntheticDatasetProvidesDevAndTestWithoutProductionDataset() throws Exception {
    Path datasetFile = syntheticDataset(directory);
    ResearchDataset dataset = new ExcelDatasetLoader().load(datasetFile);
    assertEquals(2, dataset.references(Split.DEV).size());
    assertEquals(2, dataset.references(Split.TEST).size());
    assertEquals(List.of("D1", "D2"), dataset.parserInputs(Split.DEV).stream().map(x -> x.id()).toList());
    assertEquals(List.of("T1", "T2"), dataset.parserInputs(Split.TEST).stream().map(x -> x.id()).toList());
    assertEquals(JOURNAL, dataset.parserInputs(Split.DEV).get(0).rawCitation());
    assertEquals(BOOK, dataset.parserInputs(Split.TEST).get(1).rawCitation());
    assertEquals(ExperimentSnapshot.sha(datasetFile), dataset.sha256());
  }

  @Test
  void freezesHybridDevProtocolWithSeparateImplementationAndVersions() throws Exception {
    Path dataset = syntheticDataset(directory);
    Path dev =
        syntheticHybridRun(
            directory.resolve("dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    Path protocolDirectory = freeze(dev, dataset, directory.resolve("protocol"));
    JsonNode protocol = ExperimentProtocol.read(protocolDirectory);

    assertEquals("experiment-protocol-v1", protocol.path("version").asText());
    assertTrue(protocol.path("scope").asText().contains("Separate experimental hybrid"));
    assertEquals(new ExcelDatasetLoader().load(dataset).sha256(), protocol.path("datasetSha256").asText());
    assertEquals(2, protocol.path("devRecords").asInt());
    assertEquals(2, protocol.path("testRecords").asInt());
    assertEquals(180, protocol.path("timeoutSeconds").asInt());
    assertEquals(1, protocol.path("methods").size());
    JsonNode hybrid = protocol.path("methods").path("hybrid");
    assertEquals("hybrid-rules-llm-v1", hybrid.path("promptVersion").asText());
    assertEquals("hybrid-merge-v2", hybrid.path("mergePolicyVersion").asText());
    assertEquals("hybrid-trace-v1", hybrid.path("traceVersion").asText());
    assertEquals("rules-v1", hybrid.path("rulesVersion").asText());
    assertEquals(MODEL, hybrid.path("model").asText());
    assertEquals("sha256:mock", hybrid.path("modelDigest").asText());
    assertEquals("mock-ollama", hybrid.path("ollamaVersion").asText());
    assertEquals(42, hybrid.path("settings").path("seed").asInt());
    assertEquals(protocol.path("methods").path("hybrid").path("schema"), hybrid.path("schema"));
    assertEquals(JSON.valueToTree(ExperimentSnapshot.hybridImplementation()), protocol.get("hybridImplementation"));
    assertFalse(protocol.path("implementation").isEmpty());
    assertEquals(3, protocol.path("policies").size());
    assertTrue(protocol.path("devArtifacts").has("run.json"));
    assertTrue(protocol.path("devArtifacts").has("summary.json"));
    assertTrue(protocol.path("devArtifacts").has("hybrid.jsonl"));
    Set<String> hybridKeys = new HashSet<>();
    protocol.path("hybridImplementation").fieldNames().forEachRemaining(hybridKeys::add);
    assertTrue(hybridKeys.contains("ru/ssau/bibliography/research/HybridCitationParser.class"));
    assertTrue(hybridKeys.contains("ru/ssau/bibliography/research/HybridMergePolicy.class"));

    assertDoesNotThrow(
        () ->
            ExperimentProtocol.validate(
                protocol, protocol.path("datasetSha256").asText(), protocol.path("methods"), 2, 180));

    var changedHybrid = ((ObjectNode) protocol).deepCopy();
    ((ObjectNode) changedHybrid.get("hybridImplementation")).put("fake.class", "changed");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                changedHybrid, protocol.path("datasetSha256").asText(), protocol.path("methods"), 2, 180));

    var missingHybrid = ((ObjectNode) protocol).deepCopy();
    missingHybrid.remove("hybridImplementation");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                missingHybrid, protocol.path("datasetSha256").asText(), protocol.path("methods"), 2, 180));

    for (String key : List.of("promptVersion", "mergePolicyVersion", "modelDigest", "ollamaVersion")) {
      var changed = ((ObjectNode) protocol.path("methods")).deepCopy();
      ((ObjectNode) changed.path("hybrid")).put(key, "changed");
      assertThrows(
          IllegalArgumentException.class,
          () ->
              ExperimentProtocol.validate(
                  protocol, protocol.path("datasetSha256").asText(), changed, 2, 180),
          key);
    }
    var changedSettings = ((ObjectNode) protocol.path("methods")).deepCopy();
    ((ObjectNode) changedSettings.path("hybrid").path("settings")).put("seed", 7);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                protocol, protocol.path("datasetSha256").asText(), changedSettings, 2, 180));
    var changedModel = ((ObjectNode) protocol.path("methods")).deepCopy();
    ((ObjectNode) changedModel.path("hybrid")).put("model", "other:1b");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                protocol, protocol.path("datasetSha256").asText(), changedModel, 2, 180));
    assertThrows(
        IllegalArgumentException.class,
        () -> ExperimentProtocol.validate(protocol, "changed", protocol.path("methods"), 2, 180));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                protocol, protocol.path("datasetSha256").asText(), protocol.path("methods"), 3, 180));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ExperimentProtocol.validate(
                protocol, protocol.path("datasetSha256").asText(), protocol.path("methods"), 2, 60));
  }

  @Test
  void freezeRejectsIncompleteOrUnprovenHybridDev() throws Exception {
    Path dataset = syntheticDataset(directory);
    Path warnDev =
        syntheticHybridRun(
            directory.resolve("warn-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode warnManifest = (ObjectNode) JSON.readTree(warnDev.resolve("run.json").toFile());
    warnManifest.putArray("setupWarnings").add("hybrid: metadata unavailable");
    JSON.writeValue(warnDev.resolve("run.json").toFile(), warnManifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(warnDev, dataset, directory.resolve("warn-protocol")));

    Path hashDev =
        syntheticHybridRun(
            directory.resolve("hash-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode hashManifest = (ObjectNode) JSON.readTree(hashDev.resolve("run.json").toFile());
    hashManifest.remove("hybridImplementation");
    JSON.writeValue(hashDev.resolve("run.json").toFile(), hashManifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(hashDev, dataset, directory.resolve("hash-protocol")));

    Path changedHashDev =
        syntheticHybridRun(
            directory.resolve("changed-hash-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode changedHashManifest =
        (ObjectNode) JSON.readTree(changedHashDev.resolve("run.json").toFile());
    ((ObjectNode) changedHashManifest.get("hybridImplementation")).put("fake.class", "changed");
    JSON.writeValue(changedHashDev.resolve("run.json").toFile(), changedHashManifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(changedHashDev, dataset, directory.resolve("changed-hash-protocol")));

    Path noImplDev =
        syntheticHybridRun(
            directory.resolve("no-impl-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode noImplManifest = (ObjectNode) JSON.readTree(noImplDev.resolve("run.json").toFile());
    noImplManifest.remove("implementation");
    JSON.writeValue(noImplDev.resolve("run.json").toFile(), noImplManifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(noImplDev, dataset, directory.resolve("no-impl-protocol")));

    Path timeoutDev =
        syntheticHybridRun(
            directory.resolve("timeout-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode timeoutManifest = (ObjectNode) JSON.readTree(timeoutDev.resolve("run.json").toFile());
    timeoutManifest.remove("timeoutSeconds");
    JSON.writeValue(timeoutDev.resolve("run.json").toFile(), timeoutManifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(timeoutDev, dataset, directory.resolve("timeout-protocol")));

    Path partialDev =
        syntheticHybridRun(
            directory.resolve("partial-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    ObjectNode partialManifest = (ObjectNode) JSON.readTree(partialDev.resolve("run.json").toFile());
    partialManifest.put("records", 1);
    JSON.writeValue(partialDev.resolve("run.json").toFile(), partialManifest);
    Files.writeString(partialDev.resolve("hybrid.jsonl"), Files.readAllLines(partialDev.resolve("hybrid.jsonl")).get(0) + "\n");
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(partialDev, dataset, directory.resolve("partial-protocol")));

    Path unfinishedDev =
        syntheticHybridRun(
            directory.resolve("unfinished-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    Files.delete(unfinishedDev.resolve("summary.json"));
    assertThrows(
        IllegalArgumentException.class,
        () -> freeze(unfinishedDev, dataset, directory.resolve("unfinished-protocol")));
  }

  @Test
  void protocolGuardRejectsUnfrozenLimitedAndNonHybridTestBeforeNetwork() throws Exception {
    Path dataset = syntheticDataset(directory);
    List<String[]> rejected =
        List.of(
            new String[] {"--parse-dataset=" + dataset, "--split=test", "--method=hybrid", "--output=" + directory.resolve("out1")},
            new String[] {"--parse-dataset=" + dataset, "--split=test", "--method=hybrid", "--protocol=unused", "--limit=1", "--output=" + directory.resolve("out2")},
            new String[] {"--parse-dataset=" + dataset, "--split=test", "--method=rules", "--protocol=unused", "--output=" + directory.resolve("out3")},
            new String[] {"--parse-text=" + JOURNAL, "--protocol=unused", "--output=" + directory.resolve("out4")},
            new String[] {"--parse-text=" + JOURNAL, "--method=hybrid2", "--output=" + directory.resolve("out5")},
            new String[] {"--parse-text=" + JOURNAL, "--method=hybrid", "--limit=0", "--output=" + directory.resolve("out6")});
    for (String[] arguments : rejected) {
      assertThrows(
          IllegalArgumentException.class,
          () -> ParseReferencesCommand.run(arguments),
          String.join(" ", arguments));
    }
    for (String name : List.of("out1", "out2", "out3", "out4", "out5", "out6")) {
      assertFalse(Files.exists(directory.resolve(name)), name);
    }
  }

  @Test
  void allStillDispatchesFourMethodsAndHybridIsSeparate() throws Exception {
    assertEquals(
        List.of("rules", "grobid", "ollama", "anystyle"), dispatchedMethods("all"));
    assertEquals(List.of("hybrid"), dispatchedMethods("hybrid"));
    assertEquals(List.of("rules"), dispatchedMethods("rules"));
    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> dispatchedMethods("hybrid2"));
    assertTrue(error.getMessage().contains("hybrid"));
  }

  @Test
  void parseTextHybridSavesFallbackResultAndTraceWithoutNetworkServer() throws Exception {
    Path output = directory.resolve("parse-text-hybrid");
    int exit =
        ParseReferencesCommand.run(
            new String[] {
              "--parse-text=" + JOURNAL,
              "--method=hybrid",
              "--ollama-url=http://127.0.0.1:1",
              "--model=" + MODEL,
              "--timeout-seconds=2",
              "--output=" + output
            });
    assertEquals(0, exit);
    assertTrue(Files.isRegularFile(output.resolve("run.json")));
    assertTrue(Files.isRegularFile(output.resolve("summary.json")));
    assertTrue(Files.isRegularFile(output.resolve("hybrid.jsonl")));

    JsonNode manifest = JSON.readTree(output.resolve("run.json").toFile());
    assertEquals("COMPLETED", manifest.path("executionState").asText());
    assertEquals("manual", manifest.path("split").asText());
    assertEquals(1, manifest.path("records").asInt());
    assertEquals(17, manifest.path("methods").path("hybrid").path("schema").path("required").size());
    assertEquals("hybrid-rules-llm-v1", manifest.path("methods").path("hybrid").path("promptVersion").asText());
    assertEquals("hybrid-merge-v2", manifest.path("methods").path("hybrid").path("mergePolicyVersion").asText());
    assertEquals(0, manifest.path("methods").path("hybrid").path("settings").path("temperature").asInt());
    assertEquals(42, manifest.path("methods").path("hybrid").path("settings").path("seed").asInt());
    assertTrue(manifest.has("hybridImplementation"));
    assertTrue(manifest.path("setupWarnings").toString().contains("hybrid"));

    List<String> lines = Files.readAllLines(output.resolve("hybrid.jsonl"));
    assertEquals(1, lines.size());
    JsonNode row = JSON.readTree(lines.get(0));
    assertEquals("manual-1", row.path("id").asText());
    assertEquals("hybrid", row.path("method").asText());
    assertEquals(JOURNAL, row.path("rawCitation").asText());
    assertEquals("SUCCESS", row.path("status").asText());
    assertEquals("Иванов И. И.", row.path("fields").path("AUTHORS").asText());
    assertEquals("9 (78)", row.path("fields").path("ISSUE").asText());
    assertEquals("2", row.path("fields").path("VOLUME").asText());
    assertEquals("10–20", row.path("fields").path("PAGES").asText());
    assertTrue(row.path("warnings").toString().contains("hybrid-fallback"));
    JsonNode trace = JSON.readTree(row.path("rawResponse").asText());
    assertEquals("MODEL_FALLBACK", trace.path("status").asText());
    assertFalse(trace.path("llmError").asText().isBlank());
    assertEquals(0, trace.path("modelFields").size());
    assertEquals(ReferenceField.values().length, trace.path("fieldDecisions").size());
    for (JsonNode item : trace.path("fieldDecisions")) {
      assertEquals("FALLBACK_RULE", item.path("action").asText());
    }
    assertEquals(row.path("fields"), trace.path("finalFields"));

    JsonNode summary = JSON.readTree(output.resolve("summary.json").toFile());
    assertEquals(1, summary.path("statuses").path("hybrid").path("SUCCESS").asInt());
  }

  @Test
  void savedHybridRunSupportsCommonEvaluationFormattingAndQualityReview() throws Exception {
    Path dataset = syntheticDataset(directory);
    Path run =
        syntheticHybridRun(
            directory.resolve("common-tools"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    var saved = SavedResearchRun.read(run, dataset);
    assertEquals(Split.DEV, saved.split());
    assertEquals(Set.of("hybrid"), saved.predictions().keySet());
    assertEquals(2, saved.predictions().get("hybrid").size());
    assertTrue(saved.predictions().get("hybrid").stream().allMatch(p -> p.status().equals("SUCCESS")));

    EvaluateRunCommand.run(new String[] {"--evaluate-run=" + run, "--dataset=" + dataset});
    JsonNode metrics = JSON.readTree(run.resolve("evaluation/metrics.json").toFile());
    assertEquals("dev", metrics.path("split").asText());
    assertEquals(2, metrics.path("records").asInt());
    assertTrue(metrics.path("results").has("hybrid"));
    assertEquals(ReferenceField.values().length, metrics.path("results").path("hybrid").path("fields").size());
    assertEquals(2, metrics.path("results").path("hybrid").path("summary").path("records").asInt());
    assertEquals(0, metrics.path("results").path("hybrid").path("summary").path("errors").asInt());
    assertEquals(1.0, metrics.path("results").path("hybrid").path("summary").path("microF1").asDouble(), 1e-9);
    assertEquals(2, Files.readAllLines(run.resolve("evaluation/records.jsonl")).size());

    FormatRunCommand.run(new String[] {"--format-run=" + run, "--dataset=" + dataset});
    JsonNode formatting = JSON.readTree(run.resolve("formatting/formatting.json").toFile());
    assertEquals(2, formatting.path("records").asInt());
    assertEquals("DEV", formatting.path("split").asText());
    assertTrue(formatting.path("statuses").has("hybrid"));
    List<String> formattedRows = Files.readAllLines(run.resolve("formatting/hybrid.jsonl"));
    assertEquals(2, formattedRows.size());
    Set<String> formattedIds = new HashSet<>();
    for (String line : formattedRows) {
      JsonNode row = JSON.readTree(line);
      formattedIds.add(row.path("id").asText());
      assertEquals("hybrid", row.path("method").asText());
      assertEquals("SUCCESS", row.path("sourceStatus").asText());
      assertTrue(Set.of("FORMATTED", "NEEDS_REVIEW").contains(row.path("status").asText()));
      assertFalse(row.path("context").has("expectedCitation"));
      assertFalse(row.path("context").has("expectedFields"));
    }
    assertEquals(Set.of("D1", "D2"), formattedIds);

    QualityReviewCommand.run(new String[] {"--quality-run=" + run, "--dataset=" + dataset});
    JsonNode quality = JSON.readTree(run.resolve("quality/quality_metrics.json").toFile());
    assertTrue(quality.path("formatting").has("hybrid"));
    assertTrue(quality.path("extraction").has("hybrid"));
    assertEquals("DEV", quality.path("split").asText());
    JsonNode review = JSON.readTree(run.resolve("quality/review.json").toFile());
    int hybridFormattingEntries = 0;
    for (JsonNode entry : review.path("entries")) {
      if (entry.path("kind").asText().equals("formatting") && entry.path("method").asText().equals("hybrid")) {
        hybridFormattingEntries++;
        assertEquals("", entry.path("decision").asText());
      }
    }
    assertEquals(2, hybridFormattingEntries);
  }

  @Test
  void savedTestRunRequiresFrozenProtocolHybridImplementationAndExactMetadata() throws Exception {
    Path dataset = syntheticDataset(directory);
    Path dev =
        syntheticHybridRun(
            directory.resolve("test-protocol-dev"),
            dataset,
            Split.DEV,
            hybridMethods(ENDPOINT, MODEL, 180, "sha256:mock"),
            null);
    Path protocolDirectory = freeze(dev, dataset, directory.resolve("test-protocol"));
    JsonNode protocol = ExperimentProtocol.read(protocolDirectory);
    ObjectNode methods = (ObjectNode) protocol.path("methods").deepCopy();
    Path testRun =
        syntheticHybridRun(
            directory.resolve("saved-test"),
            dataset,
            Split.TEST,
            methods,
            protocolDirectory);

    var saved = SavedResearchRun.read(testRun, dataset);
    assertEquals(Split.TEST, saved.split());
    assertEquals(Set.of("hybrid"), saved.predictions().keySet());
    assertEquals(List.of("T1", "T2"), saved.predictions().get("hybrid").stream().map(p -> p.id()).toList());

    EvaluateRunCommand.run(new String[] {"--evaluate-run=" + testRun, "--dataset=" + dataset});
    JsonNode metrics = JSON.readTree(testRun.resolve("evaluation/metrics.json").toFile());
    assertEquals("test", metrics.path("split").asText());
    assertEquals(2, metrics.path("records").asInt());
    assertTrue(metrics.path("results").has("hybrid"));
    FormatRunCommand.run(new String[] {"--format-run=" + testRun, "--dataset=" + dataset});
    assertEquals(2, Files.readAllLines(testRun.resolve("formatting/hybrid.jsonl")).size());

    Path manifestFile = testRun.resolve("run.json");
    String original = Files.readString(manifestFile);
    ObjectNode manifest = (ObjectNode) JSON.readTree(original);
    ((ObjectNode) manifest).remove("hybridImplementation");
    JSON.writeValue(manifestFile.toFile(), manifest);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    ObjectNode wrongHash = (ObjectNode) JSON.readTree(original);
    ((ObjectNode) wrongHash.get("hybridImplementation")).put("fake.class", "changed");
    JSON.writeValue(manifestFile.toFile(), wrongHash);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    ObjectNode noProtocolHash = (ObjectNode) JSON.readTree(original);
    noProtocolHash.remove("protocolSha256");
    JSON.writeValue(manifestFile.toFile(), noProtocolHash);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    ObjectNode wrongProtocolHash = (ObjectNode) JSON.readTree(original);
    wrongProtocolHash.put("protocolSha256", "0".repeat(64));
    JSON.writeValue(manifestFile.toFile(), wrongProtocolHash);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    ObjectNode changedPrompt = (ObjectNode) JSON.readTree(original);
    ((ObjectNode) changedPrompt.path("methods").path("hybrid")).put("promptVersion", "changed");
    JSON.writeValue(manifestFile.toFile(), changedPrompt);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    ObjectNode changedTimeout = (ObjectNode) JSON.readTree(original);
    changedTimeout.put("timeoutSeconds", 60);
    JSON.writeValue(manifestFile.toFile(), changedTimeout);
    assertThrows(
        IllegalArgumentException.class,
        () -> SavedResearchRun.read(testRun, dataset));

    Files.writeString(manifestFile, original);
    assertDoesNotThrow(() -> SavedResearchRun.read(testRun, dataset));
  }
}
