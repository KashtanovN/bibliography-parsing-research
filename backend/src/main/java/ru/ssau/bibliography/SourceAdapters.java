package ru.ssau.bibliography;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.time.format.*;
import java.util.*;
import ru.ssau.bibliography.SourceEnvelope.*;
import ru.ssau.bibliography.research.ReferenceField;

/** Explicit boundary mappings. Projections are read-only views, never replacements for a source. */
public final class SourceAdapters {
  private SourceAdapters() {}

  private static final Map<ReferenceField, String> RESEARCH = Map.ofEntries(
      Map.entry(ReferenceField.AUTHORS, "authors"), Map.entry(ReferenceField.TITLE, "title"),
      Map.entry(ReferenceField.CONTAINER_TITLE, "containerTitle"),
      Map.entry(ReferenceField.YEAR, "year"), Map.entry(ReferenceField.VOLUME, "volume"),
      Map.entry(ReferenceField.ISSUE, "issue"), Map.entry(ReferenceField.PAGES, "pages"),
      Map.entry(ReferenceField.PUBLISHER, "publisher"), Map.entry(ReferenceField.CITY, "city"),
      Map.entry(ReferenceField.EDITION, "edition"), Map.entry(ReferenceField.ISBN, "isbn"),
      Map.entry(ReferenceField.URL, "url"), Map.entry(ReferenceField.ACCESS_DATE, "accessDate"),
      Map.entry(ReferenceField.DOI, "doi"), Map.entry(ReferenceField.EDN, "edn"));

  /** No JSON coercion beyond the integral values already accepted by the legacy manual API. */
  public static SourceEnvelope manual(String type, JsonNode values, JsonNode config) {
    if (values == null || !values.isObject())
      throw new ApiProblem(400, Map.of("fields", "Ожидается объект с полями источника"));
    Set<String> allowed = new HashSet<>();
    config.path("fields").forEach(field -> allowed.add(field.path("name").asText()));
    Map<String, String> fields = new LinkedHashMap<>();
    List<String> unknown = new ArrayList<>();
    Map<String, String> errors = new LinkedHashMap<>();
    values.fields().forEachRemaining(entry -> {
      if (!allowed.contains(entry.getKey())) unknown.add(entry.getKey());
      else if (!entry.getValue().isTextual() && !entry.getValue().isIntegralNumber())
        errors.put(entry.getKey(), "Введите текстовое значение");
      else {
        String value = entry.getValue().asText();
        // A nonempty whitespace-only access date would otherwise disappear in the source model.
        if ("accessDate".equals(entry.getKey()) && !value.isEmpty() && value.isBlank())
          errors.put(entry.getKey(), CitationFormatter.INVALID_DATE);
        else fields.put(entry.getKey(), value);
      }
    });
    if (!unknown.isEmpty()) {
      Collections.sort(unknown);
      throw new ApiProblem(400, Map.of("fields", "Неизвестные поля: " + String.join(", ", unknown)));
    }
    if (!errors.isEmpty()) throw ApiProblem.fields(errors);
    return manual(type, fields);
  }

  /** Importers can supply all model fields, independently of the currently visible form schema. */
  public static SourceEnvelope manual(String type, Map<String, String> input) {
    Map<String, String> fields = new LinkedHashMap<>();
    input.forEach((name, value) -> {
      String target = switch (name) {
        case "author" -> "authors";
        case "journal", "collection" -> "containerTitle";
        case "documentType" -> "regulationType";
        default -> name;
      };
      if (value != null && !value.isBlank()) {
        String previous = fields.putIfAbsent(target, value);
        if (previous != null && !previous.equals(value))
          throw new IllegalArgumentException("Conflicting aliases for " + target);
      }
    });
    if (fields.containsKey("pages") && !fields.containsKey("pageMeaning")) {
      if (Set.of("book", "thesis", "abstract").contains(type)) fields.put("pageMeaning", "extent");
      else if (Set.of("journal-article", "book-chapter", "collection-article").contains(type))
        fields.put("pageMeaning", "locator");
    }
    return new SourceEnvelope(new BibliographicSource(type, fields));
  }

  public static SourceEnvelope research(Map<ReferenceField, String> input) {
    Map<String, String> fields = new LinkedHashMap<>(), remainder = new LinkedHashMap<>();
    RESEARCH.forEach((key, name) -> {
      String value = input.get(key);
      if (value != null && !value.isBlank()) fields.put(name, value);
    });
    String rawType = input.get(ReferenceField.DOCUMENT_TYPE);
    String type = BibliographicSource.resolveType(rawType);
    if (type == null && rawType != null && !rawType.isBlank())
      remainder.put("DOCUMENT_TYPE", rawType);
    String rawMeaning = input.get(ReferenceField.PAGE_MEANING);
    if (rawMeaning != null && !rawMeaning.isBlank()) {
      switch (rawMeaning.strip()) {
        case "Общий объём" -> fields.put("pageMeaning", "extent");
        case "Указатель страниц" -> fields.put("pageMeaning", "locator");
        default -> remainder.put("PAGE_MEANING", rawMeaning);
      }
    }
    String date = fields.get("accessDate");
    if (date != null) {
      try {
        fields.put("accessDate", LocalDate.parse(date,
            DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)).toString());
      } catch (DateTimeParseException ignored) {
        // ISO or invalid prediction: keep it; validation never repairs a prediction from gold.
      }
    }
    BibliographicSource source = new BibliographicSource(type, fields);
    List<Diagnostic> diagnostics = new ArrayList<>(diagnose(source));
    remainder.forEach((key, value) -> diagnostics.add(
        new Diagnostic(key, "UNMAPPED", "Нет согласованного соответствия: " + value)));
    return new SourceEnvelope(source, null, diagnostics, remainder);
  }

  public record ResearchView(Map<ReferenceField, String> fields, Set<String> unrepresented) {
    public ResearchView { fields = Map.copyOf(fields); unrepresented = Set.copyOf(unrepresented); }
  }

  /** Narrow export explicitly lists fields it cannot represent. Keep the envelope alongside it. */
  public static ResearchView researchView(SourceEnvelope input) {
    var source = input.source();
    Map<ReferenceField, String> fields = new EnumMap<>(ReferenceField.class);
    Set<String> unrepresented = new TreeSet<>(source.fields().keySet());
    RESEARCH.forEach((key, name) -> {
      if (source.fields().containsKey(name)) fields.put(key, source.fields().get(name));
      unrepresented.remove(name);
    });
    String meaning = source.fields().get("pageMeaning");
    if (meaning != null) fields.put(ReferenceField.PAGE_MEANING,
        meaning.equals("extent") ? "Общий объём" : "Указатель страниц");
    unrepresented.remove("pageMeaning");
    if (source.sourceType() != null) fields.put(ReferenceField.DOCUMENT_TYPE,
        source.sourceType().equals("internet-resource") ? "website" : source.sourceType());
    if (input.legacyRemainder() != null)
      input.legacyRemainder().fields().forEach(
          (key, value) -> fields.put(ReferenceField.valueOf(key), value));
    return new ResearchView(fields, unrepresented);
  }

  /** The work's title for HTTP responses, independently of its container or formatted text. */
  static String responseTitle(BibliographicSource source) {
    String title = source.fields().get("title");
    return title == null || title.matches("(?U)\\s*") ? null : title;
  }

  /** Only this view is filtered by UI schema; it must never overwrite the full source. */
  public static Map<String, String> manualView(BibliographicSource source, JsonNode config) {
    Map<String, String> result = new LinkedHashMap<>();
    for (JsonNode field : config.path("fields")) {
      String name = field.path("name").asText();
      String target = switch (name) {
        case "author" -> "authors";
        case "journal", "collection" -> "containerTitle";
        case "documentType" -> "regulationType";
        default -> name;
      };
      if (source.fields().containsKey(target)) result.put(name, source.fields().get(target));
    }
    return Collections.unmodifiableMap(result);
  }

  /** Retains the historical article-number display only in templates without its own field. */
  static Map<String, String> configuredFormattingView(BibliographicSource source, JsonNode config) {
    Map<String, String> result = new LinkedHashMap<>(manualView(source, config));
    if ("journal-article".equals(source.sourceType()) && !result.containsKey("pages")
        && !result.containsKey("articleNumber") && source.fields().containsKey("articleNumber")) {
      for (JsonNode field : config.path("fields")) {
        if ("pages".equals(field.path("name").asText())) {
          result.put("pages", source.fields().get("articleNumber"));
          break;
        }
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** Reconstruct the old import view from the complete source; retain only legacy presentation gaps. */
  public static Map<String, String> importView(MetadataImporter.Imported imported, JsonNode config) {
    Map<String, String> result = new LinkedHashMap<>(configuredFormattingView(imported.source().source(), config));
    for (JsonNode field : config.path("fields")) {
      String name = field.path("name").asText();
      if (!result.containsKey(name) && imported.fields().containsKey(name)) {
        String legacy = imported.fields().get(name);
        // Old responses kept empty keys even when a source field was absent.
        if (legacy.isBlank()) result.put(name, legacy);
      }
    }
    return Collections.unmodifiableMap(result);
  }

  /** Transport diagnostics retain invalid text; formatting remains responsible for readiness. */
  public static List<Diagnostic> diagnose(BibliographicSource source) {
    List<Diagnostic> issues = new ArrayList<>();
    source.fields().forEach((name, value) -> {
      String error = null;
      if (value.length() > 4000 || value.chars().anyMatch(Character::isISOControl))
        error = "Недопустимое или слишком длинное значение";
      else try {
        switch (name) {
          case "year" -> {
            if (!value.matches("[1-9][0-9]{3}")) error = "Некорректный год";
          }
          case "accessDate", "publishDate", "approvalDate" -> LocalDate.parse(value);
          case "doi" -> CitationFormatter.normalizeDoi(value);
          case "isbn" -> CitationFormatter.normalizeIsbn(value);
          case "pages" -> {
            if ("extent".equals(source.fields().get("pageMeaning"))
                && !value.matches("[1-9][0-9]*")) error = "Некорректный общий объём";
          }
          case "url" -> {
            var uri = java.net.URI.create(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawAuthority() == null || uri.getRawAuthority().isBlank()
                || uri.getRawAuthority().contains("@") || uri.getRawAuthority().startsWith(":"))
              error = "Некорректный HTTP(S) URL";
          }
          default -> { }
        }
      } catch (IllegalArgumentException | DateTimeException e) {
        error = "Некорректное значение " + name;
      }
      if (error != null) issues.add(new Diagnostic("fields." + name, "INVALID", error));
    });
    if (source.fields().containsKey("pages") && !source.fields().containsKey("pageMeaning"))
      issues.add(new Diagnostic("fields.pageMeaning", "MISSING", "Не установлена роль страниц"));
    return List.copyOf(issues);
  }
}
