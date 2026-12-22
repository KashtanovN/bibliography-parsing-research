package ru.ssau.bibliography.research;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.*;
import ru.ssau.bibliography.research.ExtractionEvaluator.*;
import ru.ssau.bibliography.research.ResearchDataset.*;

/**
 * Offline replay of the saved hybrid trace through the current {@link HybridMergePolicy}.
 *
 * <p>This command never constructs {@link RulesCitationParser}, {@link OllamaCitationParser} or any
 * other service adapter. It only validates frozen source traces, re-runs deterministic merge, and
 * evaluates the resulting predictions against the unchanged dataset.
 */
public final class HybridReplayCommand {
  static final String REPLAY_SCHEMA_VERSION = "hybrid-replay-v1";
  private static final String ORIGINAL_MERGE_VERSION = "hybrid-merge-v1";
  private static final String ORIGINAL_TRACE_VERSION = "hybrid-trace-v1";
  private static final String ORIGINAL_PROMPT_VERSION = "hybrid-rules-llm-v1";

  private static final ObjectMapper JSON =
      new ObjectMapper()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  private HybridReplayCommand() {}

  public static void run(String[] args) throws IOException {
    Map<String, String> options = options(args);
    Path sourceRun = Path.of(options.get("replay-hybrid")).toAbsolutePath().normalize();
    Path datasetFile = Path.of(options.get("dataset")).toAbsolutePath().normalize();
    Path output = Path.of(options.get("output")).toAbsolutePath().normalize();
    if (Files.exists(output))
      throw new IllegalArgumentException("Выходная папка уже существует: " + output);
    if (!Files.isDirectory(sourceRun))
      throw new IllegalArgumentException("Папка replay не найдена: " + sourceRun);
    if (!Files.isRegularFile(datasetFile))
      throw new IllegalArgumentException("Датасет не найден: " + datasetFile);

    SourceSnapshot snapshot = readSource(sourceRun, datasetFile);
    Files.createDirectories(output.getParent());
    Files.createDirectory(output);
    Files.createDirectory(output.resolve("evaluation"));

    List<Prediction> predictions = new ArrayList<>();
    List<ObjectNode> rows = new ArrayList<>();
    long replayStarted = System.nanoTime();
    for (ReplayRecord record : snapshot.records()) {
      long started = System.nanoTime();
      HybridMergePolicy.Merge merge =
          HybridMergePolicy.merge(record.raw(), record.ruleFields(), record.modelFields());
      long durationNanos = System.nanoTime() - started;
      predictions.add(new Prediction(record.id(), record.raw(), "SUCCESS", merge.fields()));
      rows.add(outputRow(record, merge, durationNanos));
    }
    long replayDurationNanos = System.nanoTime() - replayStarted;
    long replayDurationMillis = replayDurationNanos / 1_000_000L;
    writeHybridRows(output.resolve("hybrid.jsonl"), rows);

    EvaluationReport report =
        evaluate(
            snapshot.dataset(),
            snapshot.split(),
            snapshot.references(),
            predictions,
            snapshot.sourceHashes());
    writeEvaluation(output.resolve("evaluation"), report);
    writeManifest(
        output, snapshot, replayDurationMillis, predictions.size(), report);
    writeSummary(output, snapshot, replayDurationMillis, predictions.size());
    System.out.println(
        JSON.writerWithDefaultPrettyPrinter()
            .writeValueAsString(
                Map.of(
                    "output",
                    output.toString(),
                    "split",
                    snapshot.split().name().toLowerCase(Locale.ROOT),
                    "records",
                    predictions.size(),
                    "replayVersion",
                    HybridMergePolicy.VERSION,
                    "replayMergeDurationMillis",
                    replayDurationMillis)));
  }

  private static SourceSnapshot readSource(Path sourceRun, Path datasetFile) throws IOException {
    ResearchDataset dataset = new ExcelDatasetLoader().load(datasetFile);
    JsonNode manifest = JSON.readTree(sourceRun.resolve("run.json").toFile());
    requireObject(manifest, "run.json");
    requireText(manifest, "datasetSha256", "run.json");
    if (!dataset.sha256().equals(manifest.path("datasetSha256").asText()))
      throw new IllegalArgumentException("SHA-256 датасета не совпадает с исходным прогоном");
    requireText(manifest, "split", "run.json");
    Split split = split(manifest.path("split").asText());
    List<AnnotatedReference> references = dataset.references(split);
    if (manifest.path("splitSize").asInt(-1) != references.size()
        || manifest.path("records").asInt(-1) != references.size())
      throw new IllegalArgumentException("Размер выборки в run.json не совпадает с датасетом");
    if (!"COMPLETED".equals(manifest.path("executionState").asText())
        || !Files.isRegularFile(sourceRun.resolve("summary.json")))
      throw new IllegalArgumentException("Исходный прогон не завершён или нет summary.json");

    JsonNode methods = manifest.path("methods");
    if (!methods.isObject() || methods.size() != 1 || !methods.has("hybrid"))
      throw new IllegalArgumentException("Replay принимает исходный прогон только с методом hybrid");
    JsonNode hybridConfig = methods.path("hybrid");
    if (!ORIGINAL_MERGE_VERSION.equals(hybridConfig.path("mergePolicyVersion").asText()))
      throw new IllegalArgumentException(
          "Replay ожидает исходную политику " + ORIGINAL_MERGE_VERSION);
    requireText(hybridConfig, "model", "methods.hybrid");
    requireText(hybridConfig, "promptVersion", "methods.hybrid");
    requireText(hybridConfig, "traceVersion", "methods.hybrid");

    Map<String, String> sourceHashes = new TreeMap<>();
    sourceHashes.put("run.json", ExperimentSnapshot.sha(sourceRun.resolve("run.json")));
    sourceHashes.put("summary.json", ExperimentSnapshot.sha(sourceRun.resolve("summary.json")));
    Path sourceJsonl = sourceRun.resolve("hybrid.jsonl");
    sourceHashes.put("hybrid.jsonl", ExperimentSnapshot.sha(sourceJsonl));
    if (manifest.has("protocolSha256") && manifest.path("protocolSha256").isTextual()) {
      Path protocol = sourceRun.resolve("protocol");
      if (!Files.isRegularFile(protocol.resolve("protocol.json"))
          || !Files.isRegularFile(protocol.resolve("protocol.sha256")))
        throw new IllegalArgumentException("Исходный протокол не найден");
      String protocolSha = ExperimentSnapshot.sha(protocol.resolve("protocol.json"));
      if (!manifest.path("protocolSha256").asText().equals(protocolSha)
          || !Files.readString(protocol.resolve("protocol.sha256")).strip().equals(protocolSha))
        throw new IllegalArgumentException("Контрольная сумма исходного протокола не совпадает");
      sourceHashes.put(
          "protocol/protocol.json", ExperimentSnapshot.sha(protocol.resolve("protocol.json")));
      sourceHashes.put(
          "protocol/protocol.sha256",
          ExperimentSnapshot.sha(protocol.resolve("protocol.sha256")));
    }

    Map<String, String> originals = new LinkedHashMap<>();
    for (AnnotatedReference reference : references)
      originals.put(reference.input().id(), reference.input().rawCitation());
    List<ReplayRecord> records = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    List<String> lines = Files.readAllLines(sourceJsonl, StandardCharsets.UTF_8);
    for (int number = 0; number < lines.size(); number++) {
      String line = lines.get(number);
      if (line.isBlank())
        throw new IllegalArgumentException("Пустая строка в исходном hybrid.jsonl: " + (number + 1));
      JsonNode row = JSON.readTree(line);
      requireObject(row, "hybrid.jsonl:" + (number + 1));
      requireText(row, "id", "hybrid.jsonl:" + (number + 1));
      requireText(row, "rawCitation", "hybrid.jsonl:" + (number + 1));
      requireText(row, "status", "hybrid.jsonl:" + (number + 1));
      if (!"hybrid".equals(row.path("method").asText()))
        throw new IllegalArgumentException("Запись не относится к hybrid: " + (number + 1));
      if (!"SUCCESS".equals(row.path("status").asText()))
        throw new IllegalArgumentException("Исходная запись не SUCCESS: " + row.path("id").asText());
      if (!row.path("fields").isObject())
        throw new IllegalArgumentException("Нет полей в исходной записи: " + row.path("id").asText());
      if (!row.path("rawResponse").isTextual() || row.path("rawResponse").asText().isBlank())
        throw new IllegalArgumentException("Нет исходного trace в записи: " + row.path("id").asText());
      String id = row.path("id").asText();
      if (!ids.add(id))
        throw new IllegalArgumentException("Повтор ID в исходном прогоне: " + id);
      String raw = row.path("rawCitation").asText();
      if (!raw.equals(originals.get(id)))
        throw new IllegalArgumentException("Подменена исходная строка или ID: " + id);
      JsonNode trace = JSON.readTree(row.path("rawResponse").asText());
      requireObject(trace, "trace:" + id);
      if (!ORIGINAL_TRACE_VERSION.equals(trace.path("traceVersion").asText())
          || !ORIGINAL_PROMPT_VERSION.equals(trace.path("promptVersion").asText())
          || !ORIGINAL_MERGE_VERSION.equals(trace.path("mergePolicyVersion").asText()))
        throw new IllegalArgumentException("Версия исходного trace не распознана: " + id);
      if (!"MODEL_SUCCESS".equals(trace.path("status").asText()))
        throw new IllegalArgumentException("Исходный trace не MODEL_SUCCESS: " + id);
      if (!trace.has("llmError") || !trace.path("llmError").isNull())
        throw new IllegalArgumentException("Исходный trace содержит ошибку модели: " + id);
      if (!raw.equals(trace.path("rawCitation").asText()))
        throw new IllegalArgumentException("Исходная строка trace не совпадает с записью: " + id);
      if (!trace.path("ruleFields").isObject() || !trace.path("modelFields").isObject())
        throw new IllegalArgumentException("В исходном trace нет ruleFields/modelFields: " + id);
      Map<ReferenceField, String> ruleFields = fields(trace.path("ruleFields"), "ruleFields", id);
      Map<ReferenceField, String> modelFields = fields(trace.path("modelFields"), "modelFields", id);
      Map<ReferenceField, String> savedFinal = fields(trace.path("finalFields"), "finalFields", id);
      Map<ReferenceField, String> rowFields = fields(row.path("fields"), "fields", id);
      if (!savedFinal.equals(rowFields))
        throw new IllegalArgumentException("finalFields исходного trace не совпадают с записью: " + id);
      validateDecisions(trace.path("fieldDecisions"), id);
      long originalDurationMillis = row.path("durationMillis").canConvertToLong()
          ? row.path("durationMillis").asLong()
          : 0L;
      records.add(
          new ReplayRecord(id, raw, ruleFields, modelFields, trace.deepCopy(), originalDurationMillis));
    }
    List<String> actualIds = records.stream().map(ReplayRecord::id).toList();
    if (!actualIds.equals(new ArrayList<>(originals.keySet())))
      throw new IllegalArgumentException("Состав/порядок ID исходного прогона не совпадает с датасетом");
    return new SourceSnapshot(
        dataset, split, references, records, manifest, hybridConfig, sourceHashes, sourceRun);
  }

  private static void validateDecisions(JsonNode decisions, String id) {
    if (!decisions.isArray() || decisions.size() != ReferenceField.values().length)
      throw new IllegalArgumentException("Повреждён fieldDecisions в исходном trace: " + id);
    Set<String> fields = new HashSet<>();
    for (JsonNode decision : decisions) {
      if (!decision.path("field").isTextual()
          || decision.path("field").asText().isBlank()
          || !decision.path("action").isTextual()
          || decision.path("action").asText().isBlank())
        throw new IllegalArgumentException("Повреждён fieldDecisions в исходном trace: " + id);
      if (!fields.add(decision.path("field").asText()))
        throw new IllegalArgumentException("Повтор поля в fieldDecisions: " + id);
    }
  }

  private static Map<ReferenceField, String> fields(JsonNode node, String name, String id) {
    if (node == null || !node.isObject())
      throw new IllegalArgumentException("Некорректные " + name + " в исходном trace: " + id);
    EnumMap<ReferenceField, String> result = new EnumMap<>(ReferenceField.class);
    var entries = node.fields();
    while (entries.hasNext()) {
      var entry = entries.next();
      ReferenceField field;
      try {
        field = ReferenceField.valueOf(entry.getKey());
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(
            "Неизвестное поле в " + name + " исходного trace: " + entry.getKey());
      }
      if (entry.getValue().isNull()) continue;
      if (!entry.getValue().isTextual())
        throw new IllegalArgumentException("Значение поля " + name + " должно быть строкой: " + field);
      String value = entry.getValue().asText();
      if (!value.isBlank()) result.put(field, value);
    }
    return result;
  }

  private static ObjectNode outputRow(
      ReplayRecord record, HybridMergePolicy.Merge merge, long durationNanos) {
    ObjectNode row = JSON.createObjectNode();
    row.put("id", record.id());
    row.put("method", "hybrid");
    row.put("rawCitation", record.raw());
    row.put("status", "SUCCESS");
    row.set("fields", JSON.valueToTree(merge.fields()));
    var warnings = row.putArray("warnings");
    merge.manualWarnings().forEach(warnings::add);
    row.put("originalDurationMillis", record.originalDurationMillis());
    row.put("replayMergeDurationNanos", durationNanos);
    row.set("originalTrace", record.originalTrace());
    ObjectNode trace = replayTrace(record, merge);
    row.set("replayTrace", trace);
    row.put("rawResponse", trace.toString());
    return row;
  }

  private static ObjectNode replayTrace(ReplayRecord record, HybridMergePolicy.Merge merge) {
    ObjectNode trace = JSON.createObjectNode();
    trace.put("traceVersion", ORIGINAL_TRACE_VERSION);
    trace.put("replayVersion", HybridMergePolicy.VERSION);
    trace.put("replayKind", "offline-hybrid-merge-replay");
    trace.put("sourceMergePolicyVersion", ORIGINAL_MERGE_VERSION);
    trace.put("status", "OFFLINE_REPLAY");
    trace.put("rawCitation", record.raw());
    trace.set("ruleFields", JSON.valueToTree(record.ruleFields()));
    trace.set("modelFields", JSON.valueToTree(record.modelFields()));
    trace.set("fieldDecisions", decisions(merge.decisions()));
    trace.set("finalFields", JSON.valueToTree(merge.fields()));
    return trace;
  }

  private static ArrayNode decisions(List<HybridMergePolicy.Decision> decisions) {
    ArrayNode array = JSON.createArrayNode();
    for (HybridMergePolicy.Decision decision : decisions) {
      ObjectNode item = array.addObject();
      item.put("field", decision.field().name());
      item.put("action", decision.action());
      item.put("ruleValue", decision.ruleValue());
      item.put("modelValue", decision.modelValue());
      item.put("finalValue", decision.finalValue());
      item.put("note", decision.note());
    }
    return array;
  }

  private static void writeHybridRows(Path file, List<ObjectNode> rows) throws IOException {
    try (var writer =
        Files.newBufferedWriter(
            file,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE)) {
      for (ObjectNode row : rows) {
        writer.write(JSON.writeValueAsString(row));
        writer.newLine();
      }
    }
  }

  private static EvaluationReport evaluate(
      ResearchDataset dataset,
      Split split,
      List<AnnotatedReference> references,
      List<Prediction> predictions,
      Map<String, String> sourceHashes) {
    ExtractionEvaluator evaluator = new ExtractionEvaluator();
    Result overall = evaluator.evaluate(references, predictions);
    Map<String, Prediction> byId = new LinkedHashMap<>();
    for (Prediction prediction : predictions) byId.put(prediction.id(), prediction);
    Map<String, Summary> bySourceType = new TreeMap<>();
    Map<String, Summary> byStandard = new TreeMap<>();
    Map<String, List<AnnotatedReference>> sourceGroups = new LinkedHashMap<>();
    Map<String, List<AnnotatedReference>> standardGroups = new LinkedHashMap<>();
    for (AnnotatedReference reference : references) {
      sourceGroups
          .computeIfAbsent(reference.sourceType(), ignored -> new ArrayList<>())
          .add(reference);
      standardGroups
          .computeIfAbsent(reference.formatting().standard(), ignored -> new ArrayList<>())
          .add(reference);
    }
    for (var entry : sourceGroups.entrySet())
      bySourceType.put(entry.getKey(), evaluator.evaluate(entry.getValue(), subset(byId, entry.getValue())).summary());
    for (var entry : standardGroups.entrySet())
      byStandard.put(entry.getKey(), evaluator.evaluate(entry.getValue(), subset(byId, entry.getValue())).summary());
    return new EvaluationReport(
        dataset.sha256(), split, references.size(), overall, bySourceType, byStandard, sourceHashes);
  }

  private static List<Prediction> subset(
      Map<String, Prediction> byId, List<AnnotatedReference> references) {
    List<Prediction> result = new ArrayList<>();
    for (AnnotatedReference reference : references) result.add(byId.get(reference.input().id()));
    return result;
  }

  private static void writeEvaluation(Path output, EvaluationReport report) throws IOException {
    Map<String, Object> metrics = new LinkedHashMap<>();
    metrics.put("createdAt", Instant.now().toString());
    metrics.put("datasetSha256", report.datasetSha256());
    metrics.put("split", report.split().name().toLowerCase(Locale.ROOT));
    metrics.put("records", report.records());
    metrics.put("replayVersion", HybridMergePolicy.VERSION);
    metrics.put("originalMergePolicyVersion", ORIGINAL_MERGE_VERSION);
    metrics.put("normalizationVersion", FieldNormalization.VERSION);
    metrics.put("overall", report.overall().summary());
    metrics.put("fields", report.overall().fields());
    metrics.put("bySourceType", report.bySourceType());
    metrics.put("byStandard", report.byStandard());
    metrics.put("sourceHashes", report.sourceHashes());
    metrics.put(
        "scope",
        "Offline replay merge. Оценка извлечения, не оформление по ГОСТ. Ошибки сервисов не"
            + " перегенерировались и в этой выборке отсутствуют.");
    JSON.writerWithDefaultPrettyPrinter()
        .writeValue(output.resolve("metrics.json").toFile(), metrics);
    writeCsv(output.resolve("summary.csv"), summaryRows(report));
    writeCsv(output.resolve("field_metrics.csv"), fieldRows(report.overall()));
    writeCsv(output.resolve("differences.csv"), differenceRows(report.overall()));
  }

  private static List<List<String>> summaryRows(EvaluationReport report) {
    List<List<String>> rows = new ArrayList<>();
    rows.add(
        List.of(
            "group",
            "records",
            "success",
            "empty",
            "errors",
            "tp",
            "fp",
            "fn",
            "precision",
            "recall",
            "micro_f1",
            "macro_f1",
            "macro_fields",
            "fully_correct",
            "fully_correct_eligible",
            "fully_correct_excluded_ambiguous",
            "fully_correct_rate",
            "extra_filled_fields",
            "conflicting_fields"));
    rows.add(summaryRow("overall", report.overall().summary()));
    report.bySourceType().forEach((key, value) -> rows.add(summaryRow("sourceType:" + key, value)));
    report.byStandard().forEach((key, value) -> rows.add(summaryRow("standard:" + key, value)));
    return rows;
  }

  private static List<String> summaryRow(String group, Summary summary) {
    return List.of(
        group,
        "" + summary.records(),
        "" + summary.success(),
        "" + summary.empty(),
        "" + summary.errors(),
        "" + summary.tp(),
        "" + summary.fp(),
        "" + summary.fn(),
        number(summary.precision()),
        number(summary.recall()),
        number(summary.microF1()),
        number(summary.macroF1()),
        "" + summary.macroFields(),
        "" + summary.fullyCorrect(),
        "" + summary.fullyCorrectEligible(),
        "" + summary.fullyCorrectExcludedAmbiguous(),
        number(summary.fullyCorrectRate()),
        "" + summary.extraFilledFields(),
        "" + summary.conflictingFields());
  }

  private static List<List<String>> fieldRows(Result result) {
    List<List<String>> rows = new ArrayList<>();
    rows.add(
        List.of(
            "field",
            "tp",
            "fp",
            "fn",
            "excluded_ambiguous",
            "compared_non_empty_pairs",
            "precision",
            "recall",
            "f1"));
    result
        .fields()
        .forEach(
            (field, value) ->
                rows.add(
                    List.of(
                        field.name(),
                        "" + value.tp(),
                        "" + value.fp(),
                        "" + value.fn(),
                        "" + value.excludedAmbiguous(),
                        "" + value.comparedNonEmptyPairs(),
                        number(value.precision()),
                        number(value.recall()),
                        number(value.f1()))));
    return rows;
  }

  private static List<List<String>> differenceRows(Result result) {
    List<List<String>> rows = new ArrayList<>();
    rows.add(
        List.of(
            "id",
            "field",
            "kind",
            "expected",
            "predicted",
            "raw_citation",
            "lexical_presence"));
    for (Difference difference : result.differences())
      rows.add(
          List.of(
              difference.id(),
              difference.field().name(),
              difference.kind(),
              Objects.toString(difference.expected(), ""),
              Objects.toString(difference.predicted(), ""),
              difference.rawCitation(),
              difference.lexicalPresence()));
    return rows;
  }

  private static void writeManifest(
      Path output,
      SourceSnapshot snapshot,
      long replayDurationMillis,
      int records,
      EvaluationReport report)
      throws IOException {
    ObjectNode manifest = JSON.createObjectNode();
    manifest.put("createdAt", Instant.now().toString());
    manifest.put("purpose", "offline-hybrid-merge-replay; не живой запрос к Qwen");
    manifest.put("schemaVersion", REPLAY_SCHEMA_VERSION);
    manifest.put("executionState", "COMPLETED");
    manifest.put("datasetSha256", snapshot.dataset().sha256());
    manifest.put("split", snapshot.split().name().toLowerCase(Locale.ROOT));
    manifest.put("splitSize", snapshot.references().size());
    manifest.put("records", records);
    manifest.put("replayVersion", HybridMergePolicy.VERSION);
    manifest.put("originalMergePolicyVersion", ORIGINAL_MERGE_VERSION);
    manifest.put("replayMergeDurationMillis", replayDurationMillis);
    manifest.put("sourceRun", snapshot.sourceRun().toString());
    manifest.set("sourceHashes", JSON.valueToTree(snapshot.sourceHashes()));
    manifest.set("originalHybridConfig", snapshot.hybridConfig().deepCopy());
    manifest.set(
        "currentHybridImplementation",
        JSON.valueToTree(ExperimentSnapshot.hybridImplementation()));
    manifest.put("evaluationRecords", report.overall().summary().records());
    JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve("run.json").toFile(), manifest);
  }

  private static void writeSummary(
      Path output, SourceSnapshot snapshot, long replayDurationMillis, int records)
      throws IOException {
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("output", output.toAbsolutePath().normalize().toString());
    summary.put("records", records);
    summary.put("replayVersion", HybridMergePolicy.VERSION);
    summary.put("originalMergePolicyVersion", ORIGINAL_MERGE_VERSION);
    summary.put("replayMergeDurationMillis", replayDurationMillis);
    summary.put("statuses", Map.of("hybrid", Map.of("SUCCESS", records)));
    JSON.writerWithDefaultPrettyPrinter()
        .writeValue(output.resolve("summary.json").toFile(), summary);
  }

  private static void writeCsv(Path file, List<List<String>> rows) throws IOException {
    try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      for (List<String> row : rows) {
        writer.write(
            row.stream()
                .map(s -> "\"" + s.replace("\"", "\"\"") + "\"")
                .collect(java.util.stream.Collectors.joining(",")));
        writer.newLine();
      }
    }
  }

  private static String number(Double value) {
    return value == null ? "" : String.format(Locale.ROOT, "%.6f", value);
  }

  private static Split split(String value) {
    try {
      return Split.valueOf(value.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Нужен split dev или test");
    }
  }

  private static void requireObject(JsonNode node, String name) {
    if (node == null || !node.isObject()) throw new IllegalArgumentException("Некорректный " + name);
  }

  private static void requireText(JsonNode node, String field, String name) {
    if (node == null || !node.path(field).isTextual())
      throw new IllegalArgumentException("Нет текстового поля " + field + " в " + name);
  }

  private static Map<String, String> options(String[] args) {
    Map<String, String> options = new LinkedHashMap<>();
    for (String arg : args) {
      int equals = arg.indexOf('=');
      if (!arg.startsWith("--") || equals < 3 || equals == arg.length() - 1)
        throw new IllegalArgumentException("Ожидается --имя=значение");
      String key = arg.substring(2, equals);
      if (!Set.of("replay-hybrid", "dataset", "output").contains(key)
          || options.putIfAbsent(key, arg.substring(equals + 1)) != null)
        throw new IllegalArgumentException("Неизвестный или повторный параметр: --" + key);
    }
    if (!options.keySet().containsAll(Set.of("replay-hybrid", "dataset", "output")))
      throw new IllegalArgumentException("Нужны --replay-hybrid, --dataset и --output");
    return options;
  }

  private record ReplayRecord(
      String id,
      String raw,
      Map<ReferenceField, String> ruleFields,
      Map<ReferenceField, String> modelFields,
      JsonNode originalTrace,
      long originalDurationMillis) {
    ReplayRecord {
      ruleFields = Map.copyOf(ruleFields);
      modelFields = Map.copyOf(modelFields);
    }
  }

  private record SourceSnapshot(
      ResearchDataset dataset,
      Split split,
      List<AnnotatedReference> references,
      List<ReplayRecord> records,
      JsonNode manifest,
      JsonNode hybridConfig,
      Map<String, String> sourceHashes,
      Path sourceRun) {
    SourceSnapshot {
      references = List.copyOf(references);
      records = List.copyOf(records);
      sourceHashes = Map.copyOf(sourceHashes);
    }
  }

  private record EvaluationReport(
      String datasetSha256,
      Split split,
      int records,
      Result overall,
      Map<String, Summary> bySourceType,
      Map<String, Summary> byStandard,
      Map<String, String> sourceHashes) {}
}
