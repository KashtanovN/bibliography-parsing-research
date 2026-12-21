package ru.ssau.bibliography.research;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

final class HybridTestSupport {
  static final String MODEL = "qwen3:8b";
  static final String ENDPOINT = "http://127.0.0.1:11434";
  static final String JOURNAL =
      "Иванов И.И. Методы анализа // Научный журнал. 2021. Т. 2. № 9 (78). С. 10–20.";
  static final String BOOK = "Петров П.П. Основы анализа. — М.: Наука, 2019. — 320 с.";
  private static final ObjectMapper JSON = new ObjectMapper();

  private HybridTestSupport() {}

  static Map<ReferenceField, String> fieldMap(Object... pairs) {
    if (pairs.length % 2 != 0) throw new IllegalArgumentException("Нужны пары поле/значение");
    var fields = new EnumMap<ReferenceField, String>(ReferenceField.class);
    for (int i = 0; i < pairs.length; i += 2) {
      fields.put((ReferenceField) pairs[i], (String) pairs[i + 1]);
    }
    return fields;
  }

  static ObjectNode modelFields(Object... pairs) {
    if (pairs.length % 2 != 0) throw new IllegalArgumentException("Нужны пары поле/значение");
    ObjectNode fields = JSON.createObjectNode();
    for (ReferenceField field : ReferenceField.values()) fields.putNull(field.name());
    for (int i = 0; i < pairs.length; i += 2) {
      String value = (String) pairs[i + 1];
      if (value == null) fields.putNull(((ReferenceField) pairs[i]).name());
      else fields.put(((ReferenceField) pairs[i]).name(), value);
    }
    return fields;
  }

  static String chatResponse(String model, ObjectNode fields) {
    try {
      return JSON.writeValueAsString(
          Map.of(
              "model",
              model,
              "done",
              true,
              "done_reason",
              "stop",
              "message",
              Map.of("content", JSON.writeValueAsString(fields))));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  static ObjectNode hybridConfiguration(
      String endpoint, String model, long timeoutSeconds, String modelDigest) {
    var parser =
        new HybridCitationParser(
            URI.create(endpoint), model, Duration.ofSeconds(timeoutSeconds));
    ObjectNode config = (ObjectNode) JSON.valueToTree(parser.configuration());
    config.put("ollamaVersion", "mock-ollama");
    config.put("modelDigest", modelDigest);
    config.putObject("modelDetails").put("quantization_level", "Q4_K_M");
    return config;
  }

  static ObjectNode hybridMethods(
      String endpoint, String model, long timeoutSeconds, String modelDigest) {
    ObjectNode methods = JSON.createObjectNode();
    methods.set("hybrid", hybridConfiguration(endpoint, model, timeoutSeconds, modelDigest));
    return methods;
  }

  static Path syntheticHybridRun(
      Path run, Path datasetFile, ResearchDataset.Split split, ObjectNode methods, Path protocol)
      throws IOException {
    ResearchDataset dataset = new ExcelDatasetLoader().load(datasetFile);
    List<ResearchDataset.AnnotatedReference> references = dataset.references(split);
    Files.createDirectories(run);
    var manifest = JSON.createObjectNode();
    manifest.put("createdAt", "2026-12-21T00:00:00Z");
    manifest.put("purpose", "raw-extraction-predictions; not quality metrics");
    manifest.put("schemaVersion", "experiment-run-v2");
    manifest.put("executionState", "COMPLETED");
    manifest.put("datasetSha256", dataset.sha256());
    manifest.put("split", split.name().toLowerCase(Locale.ROOT));
    manifest.put("splitSize", dataset.references(split).size());
    manifest.put("records", references.size());
    manifest.put("timeoutSeconds", 180);
    manifest.set("environment", JSON.valueToTree(ExperimentSnapshot.environment()));
    manifest.set("implementation", JSON.valueToTree(ExperimentSnapshot.implementation()));
    if (methods.has("hybrid"))
      manifest.set("hybridImplementation", JSON.valueToTree(ExperimentSnapshot.hybridImplementation()));
    manifest.set("methods", methods.deepCopy());
    manifest.putArray("setupWarnings");
    if (protocol != null) {
      ExperimentProtocol.copy(protocol, run.resolve("protocol"));
      manifest.put(
          "protocolSha256", ExperimentSnapshot.sha(protocol.resolve("protocol.json")));
    }
    JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("run.json").toFile(), manifest);
    var summary = JSON.createObjectNode();
    summary.put("output", run.toAbsolutePath().normalize().toString());
    summary.put("records", references.size());
    var statuses = summary.putObject("statuses").putObject("hybrid");
    statuses.put("SUCCESS", references.size());
    JSON.writerWithDefaultPrettyPrinter().writeValue(run.resolve("summary.json").toFile(), summary);
    try (var writer = Files.newBufferedWriter(run.resolve("hybrid.jsonl"))) {
      int sequence = 0;
      for (var reference : references) {
        var row = JSON.createObjectNode();
        row.put("id", reference.input().id());
        row.put("method", "hybrid");
        row.put("rawCitation", reference.input().rawCitation());
        row.put("sequence", ++sequence);
        row.put("startedAt", Instant.parse("2026-12-21T00:00:00Z").toString());
        row.set("fields", JSON.valueToTree(reference.expectedFields()));
        row.putArray("warnings")
            .add(
                "hybrid: правила -> Qwen -> детерминированная проверка/объединение; оценка"
                    + " качества не выполнялась");
        row.putNull("rawResponse");
        row.put("status", reference.expectedFields().isEmpty() ? "EMPTY" : "SUCCESS");
        row.put("finishedAt", Instant.parse("2026-12-21T00:00:00Z").toString());
        row.put("durationMillis", 0);
        writer.write(JSON.writeValueAsString(row));
        writer.newLine();
      }
    }
    return run;
  }

  static Path syntheticDataset(Path directory) throws IOException {
    Path file = directory.resolve("synthetic-hybrid-dataset.xlsx");
    try (var book = new XSSFWorkbook()) {
      var sheet = book.createSheet("Датасет");
      var columns = new LinkedHashSet<String>();
      for (ReferenceField field : ReferenceField.values()) columns.add(field.header());
      columns.addAll(
          List.of(
              "ID",
              "Исходная ссылка",
              "Часть набора",
              "Группа разделения",
              "Тип исходного списка",
              "Применяемый ГОСТ",
              "URL выбранной сетевой версии",
              "Дата обращения для оформления",
              "Вариант оформления",
              "Примечания к разметке"));
      Row header = sheet.createRow(0);
      int index = 0;
      for (String name : columns) header.createCell(index++).setCellValue(name);
      Map<String, Integer> columnIndex = new HashMap<>();
      for (Cell cell : header) columnIndex.put(cell.getStringCellValue(), cell.getColumnIndex());
      addRow(sheet, columnIndex, 1, "D1", "dev", "synthetic-dev-1", JOURNAL, journalExpected());
      addRow(sheet, columnIndex, 2, "D2", "dev", "synthetic-dev-2", BOOK, bookExpected());
      addRow(sheet, columnIndex, 3, "T1", "test", "synthetic-test-1", JOURNAL, journalExpected());
      addRow(sheet, columnIndex, 4, "T2", "test", "synthetic-test-2", BOOK, bookExpected());
      try (var output = Files.newOutputStream(file)) {
        book.write(output);
      }
    }
    return file;
  }

  private static Map<ReferenceField, String> journalExpected() {
    return fieldMap(
        ReferenceField.AUTHORS,
        "Иванов И. И.",
        ReferenceField.TITLE,
        "Методы анализа",
        ReferenceField.CONTAINER_TITLE,
        "Научный журнал",
        ReferenceField.YEAR,
        "2021",
        ReferenceField.VOLUME,
        "2",
        ReferenceField.ISSUE,
        "9 (78)",
        ReferenceField.PAGES,
        "10–20",
        ReferenceField.PAGE_MEANING,
        "Указатель страниц",
        ReferenceField.DOCUMENT_TYPE,
        "Журнальная статья");
  }

  private static Map<ReferenceField, String> bookExpected() {
    return fieldMap(
        ReferenceField.AUTHORS,
        "Петров П. П.",
        ReferenceField.TITLE,
        "Основы анализа",
        ReferenceField.YEAR,
        "2019",
        ReferenceField.PAGES,
        "320",
        ReferenceField.PAGE_MEANING,
        "Общий объём",
        ReferenceField.PUBLISHER,
        "Наука",
        ReferenceField.CITY,
        "М.",
        ReferenceField.DOCUMENT_TYPE,
        "Книга");
  }

  private static void addRow(
      org.apache.poi.ss.usermodel.Sheet sheet,
      Map<String, Integer> columns,
      int rowIndex,
      String id,
      String split,
      String group,
      String rawCitation,
      Map<ReferenceField, String> expected) {
    Row row = sheet.createRow(rowIndex);
    put(row, columns, "ID", id);
    put(row, columns, "Исходная ссылка", rawCitation);
    put(row, columns, "Часть набора", split);
    put(row, columns, "Группа разделения", group);
    put(row, columns, "Тип исходного списка", "ВКР");
    put(row, columns, "Применяемый ГОСТ", "ГОСТ Р 7.0.5–2008");
    for (var entry : expected.entrySet()) {
      put(row, columns, entry.getKey().header(), entry.getValue());
    }
  }

  private static void put(Row row, Map<String, Integer> columns, String name, String value) {
    row.createCell(columns.get(name)).setCellValue(value);
  }
}
