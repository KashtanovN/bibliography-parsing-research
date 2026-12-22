package ru.ssau.bibliography.research;

import static org.junit.jupiter.api.Assertions.*;
import static ru.ssau.bibliography.research.HybridTestSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.ssau.bibliography.research.ResearchDataset.*;

class HybridReplayCommandTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path directory;

  @Test
  void replaysSyntheticDevOfflineAndWritesV2Metrics() throws Exception {
    Path datasetFile = syntheticDataset(directory);
    Path source = writeV1Run(directory.resolve("source"), datasetFile, Split.DEV);
    Path output = directory.resolve("replay-v2");

    HybridReplayCommand.run(
        new String[] {
          "--replay-hybrid=" + source,
          "--dataset=" + datasetFile,
          "--output=" + output
        });

    JsonNode manifest = JSON.readTree(output.resolve("run.json").toFile());
    assertEquals("hybrid-replay-v1", manifest.path("schemaVersion").asText());
    assertEquals("hybrid-merge-v2", manifest.path("replayVersion").asText());
    assertEquals("hybrid-merge-v1", manifest.path("originalMergePolicyVersion").asText());
    assertEquals("dev", manifest.path("split").asText());
    assertEquals(2, manifest.path("records").asInt());
    assertTrue(manifest.path("sourceHashes").has("hybrid.jsonl"));
    assertEquals(
        manifest.path("sourceHashes").path("hybrid.jsonl").asText(),
        ExperimentSnapshot.sha(source.resolve("hybrid.jsonl")));

    List<JsonNode> rows = new ArrayList<>();
    for (String line : Files.readAllLines(output.resolve("hybrid.jsonl"))) rows.add(JSON.readTree(line));
    assertEquals(2, rows.size());
    for (JsonNode row : rows) {
      assertEquals("SUCCESS", row.path("status").asText());
      assertEquals("OFFLINE_REPLAY", row.path("replayTrace").path("status").asText());
      assertEquals("hybrid-merge-v2", row.path("replayTrace").path("replayVersion").asText());
      assertFalse(row.path("replayTrace").has("llmRawResponse"));
    }

    JsonNode metrics = JSON.readTree(output.resolve("evaluation/metrics.json").toFile());
    assertEquals(2, metrics.path("overall").path("records").asInt());
    assertEquals("hybrid-merge-v2", metrics.path("replayVersion").asText());
    assertEquals(17, metrics.path("fields").size());
    assertTrue(metrics.path("byStandard").size() >= 1);
    assertTrue(metrics.path("bySourceType").size() >= 1);
    assertTrue(Files.isRegularFile(output.resolve("evaluation/field_metrics.csv")));
    assertTrue(Files.isRegularFile(output.resolve("evaluation/summary.csv")));
  }

  @Test
  void rejectsExistingOutputFolder() throws Exception {
    Path datasetFile = syntheticDataset(directory);
    Path source = writeV1Run(directory.resolve("source-exists"), datasetFile, Split.DEV);
    Path output = directory.resolve("exists");
    Files.createDirectory(output);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            HybridReplayCommand.run(
                new String[] {
                  "--replay-hybrid=" + source,
                  "--dataset=" + datasetFile,
                  "--output=" + output
                }));
  }

  @Test
  void rejectsDuplicateIdsInSourceTrace() throws Exception {
    Path datasetFile = syntheticDataset(directory);
    Path source = writeV1Run(directory.resolve("source-dup"), datasetFile, Split.DEV);
    String first = Files.readAllLines(source.resolve("hybrid.jsonl")).get(0);
    Files.writeString(source.resolve("hybrid.jsonl"), first + "\n" + first + "\n");
    Path output = directory.resolve("duplicate-out");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            HybridReplayCommand.run(
                new String[] {
                  "--replay-hybrid=" + source,
                  "--dataset=" + datasetFile,
                  "--output=" + output
                }));
    assertFalse(Files.exists(output));
  }

  @Test
  void rejectsSourceTraceWithNonSuccessStatus() throws Exception {
    Path datasetFile = syntheticDataset(directory);
    Path source = writeV1Run(directory.resolve("source-status"), datasetFile, Split.DEV);
    String line = Files.readAllLines(source.resolve("hybrid.jsonl")).get(0);
    ObjectNode row = (ObjectNode) JSON.readTree(line);
    ObjectNode trace = (ObjectNode) JSON.readTree(row.path("rawResponse").asText());
    trace.put("status", "MODEL_FALLBACK");
    row.put("rawResponse", JSON.writeValueAsString(trace));
    Files.writeString(source.resolve("hybrid.jsonl"), JSON.writeValueAsString(row) + "\n");
    Path output = directory.resolve("status-out");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            HybridReplayCommand.run(
                new String[] {
                  "--replay-hybrid=" + source,
                  "--dataset=" + datasetFile,
                  "--output=" + output
                }));
    assertFalse(Files.exists(output));
  }

  private static Path writeV1Run(Path run, Path datasetFile, Split split) throws Exception {
    ResearchDataset dataset = new ExcelDatasetLoader().load(datasetFile);
    List<AnnotatedReference> references = dataset.references(split);
    Files.createDirectories(run);
    ObjectNode manifest = JSON.createObjectNode();
    manifest.put("createdAt", "2026-12-21T00:00:00Z");
    manifest.put("purpose", "raw-extraction-predictions; not quality metrics");
    manifest.put("schemaVersion", "experiment-run-v2");
    manifest.put("executionState", "COMPLETED");
    manifest.put("datasetSha256", dataset.sha256());
    manifest.put("split", split.name().toLowerCase());
    manifest.put("splitSize", references.size());
    manifest.put("records", references.size());
    manifest.put("timeoutSeconds", 180);
    ObjectNode methods = manifest.putObject("methods");
    ObjectNode hybrid = methods.putObject("hybrid");
    hybrid.put("mergePolicyVersion", "hybrid-merge-v1");
    hybrid.put("promptVersion", "hybrid-rules-llm-v1");
    hybrid.put("traceVersion", "hybrid-trace-v1");
    hybrid.put("model", "qwen3:8b");
    manifest.putArray("setupWarnings");
    JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("run.json").toFile(), manifest);
    ObjectNode summary = JSON.createObjectNode();
    summary.put("records", references.size());
    summary.put("output", run.toAbsolutePath().normalize().toString());
    summary.putObject("statuses").putObject("hybrid").put("SUCCESS", references.size());
    JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("summary.json").toFile(), summary);

    try (var writer = Files.newBufferedWriter(run.resolve("hybrid.jsonl"))) {
      for (AnnotatedReference reference : references) {
        ObjectNode row = JSON.createObjectNode();
        row.put("id", reference.input().id());
        row.put("method", "hybrid");
        row.put("rawCitation", reference.input().rawCitation());
        row.put("status", "SUCCESS");
        row.set("fields", JSON.valueToTree(reference.expectedFields()));
        row.putArray("warnings").add("synthetic v1 trace");
        row.put("rawResponse", JSON.writeValueAsString(v1Trace(reference)));
        row.put("startedAt", "2026-12-21T00:00:00Z");
        row.put("finishedAt", "2026-12-21T00:00:00Z");
        row.put("durationMillis", 1000);
        writer.write(JSON.writeValueAsString(row));
        writer.newLine();
      }
    }
    return run;
  }

  private static ObjectNode v1Trace(AnnotatedReference reference) {
    ObjectNode trace = JSON.createObjectNode();
    trace.put("traceVersion", "hybrid-trace-v1");
    trace.put("promptVersion", "hybrid-rules-llm-v1");
    trace.put("mergePolicyVersion", "hybrid-merge-v1");
    trace.put("rulesVersion", "rules-v1");
    trace.put("status", "MODEL_SUCCESS");
    trace.put("rawCitation", reference.input().rawCitation());
    trace.set("ruleFields", JSON.valueToTree(reference.expectedFields()));
    trace.set("modelFields", JSON.valueToTree(reference.expectedFields()));
    trace.put("llmRawResponse", "synthetic");
    trace.putNull("llmError");
    var decisions = trace.putArray("fieldDecisions");
    for (ReferenceField field : ReferenceField.values()) {
      ObjectNode item = decisions.addObject();
      item.put("field", field.name());
      item.put("action", reference.expectedFields().containsKey(field) ? "AGREED" : "EMPTY");
      item.put("ruleValue", reference.expectedFields().get(field));
      item.put("modelValue", reference.expectedFields().get(field));
      item.put("finalValue", reference.expectedFields().get(field));
      item.putNull("note");
    }
    trace.set("finalFields", JSON.valueToTree(reference.expectedFields()));
    return trace;
  }
}
