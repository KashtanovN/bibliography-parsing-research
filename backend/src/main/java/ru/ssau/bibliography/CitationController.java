package ru.ssau.bibliography;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.ssau.bibliography.CitationFormattingService.ConfiguredRules;

@RestController
@RequestMapping("/api")
public class CitationController {
  private final StandardService standards;
  private final CitationFormattingService formatting;
  private final MetadataImporter importer;

  @Autowired
  public CitationController(StandardService standards, CitationFormattingService formatting,
      MetadataImporter importer) {
    this.standards = standards;
    this.formatting = formatting;
    this.importer = importer;
  }

  public CitationController(StandardService standards, CitationFormatter formatter,
      MetadataImporter importer, ObjectMapper mapper) {
    this(standards, new CitationFormattingService(formatter.clock(), formatter,
        new SharedCitationFormatter(formatter.clock())), importer);
  }

  @GetMapping({"/health/", "/health"})
  public ResponseEntity<?> health() {
    try {
      standards.current();
      return ResponseEntity.ok(Map.of("status", "ok"));
    } catch (ApiProblem e) {
      return ResponseEntity.status(503).body(Map.of("status", "not_ready"));
    } catch (Exception e) {
      return ResponseEntity.status(503).body(Map.of("status", "unavailable"));
    }
  }

  @GetMapping({"/schema/", "/schema"})
  public JsonNode schema() {
    return standards.current().schema;
  }

  @PostMapping({"/format/", "/format"})
  public Map<String, Object> format(@RequestBody JsonNode body) {
    String kind = requiredText(body, "source_type", 80);
    JsonNode fields = body.get("fields");
    if (fields == null || !fields.isObject())
      throw new ApiProblem(400, "Ожидается объект с полями источника");
    var standard = standards.current();
    var rules = new ConfiguredRules(standard.schema);
    JsonNode config = rules.configFor(kind);
    if (config == null)
      throw new ApiProblem(400, Map.of("source_type", "Выберите существующий тип источника"));
    var source = SourceAdapters.manual(kind, fields, config);
    var result = formatting.format(source, rules, formatting.currentContext());
    if (!result.issues().isEmpty()) throw ApiProblem.fields(result.issues());
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("title", SourceAdapters.responseTitle(source.source()));
    response.put("source_type", source.source().sourceType());
    response.put("formatted", result.formatted());
    response.put("standard", standard.key);
    response.put("version", standard.version);
    return response;
  }

  @PostMapping({"/import/", "/import"})
  public Map<String, Object> importReference(@RequestBody JsonNode body) {
    String identifier = requiredText(body, "identifier", 512);
    var imported = importer.importReference(identifier);
    var standard = standards.current();
    var rules = new ConfiguredRules(standard.schema);
    String type = imported.source().source().sourceType();
    String templateType = rules.templateType(type);
    JsonNode config = rules.configFor(type);
    // The complete source drives the view; legacy-only empty keys/article-number remain compatible.
    Map<String, String> fields = config == null ? Map.of() : SourceAdapters.importView(imported, config);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("title", SourceAdapters.responseTitle(imported.source().source()));
    result.put("source_type", type);
    result.put("template_type", templateType);
    result.put("fields", fields);
    result.put("provider", imported.provider());
    result.put("source_url", imported.sourceUrl());
    result.put("identifier", imported.identifier());
    result.put("standard", standard.key);
    result.put("version", standard.version);
    var formatted = formatting.format(imported.source(), rules, formatting.currentContext());
    result.put("formatted", formatted.formatted());
    result.put("errors", formatted.issues());
    List<String> warnings =
        new ArrayList<>(List.of("Проверьте импортированные сведения по первоисточнику."));
    if (formatted.formatted() == null)
      warnings.add(
          "Источник найден, но для оформления нужно заполнить или исправить отмеченные поля.");
    result.put("warnings", warnings);
    return result;
  }

  private String requiredText(JsonNode body, String name, int max) {
    if (body == null || !body.isObject() || !body.path(name).isTextual())
      throw new ApiProblem(400, "Проверьте поле " + name);
    String value = body.get(name).asText().strip();
    if (value.isEmpty() || value.length() > max)
      throw new ApiProblem(400, "Проверьте поле " + name);
    return value;
  }
}
