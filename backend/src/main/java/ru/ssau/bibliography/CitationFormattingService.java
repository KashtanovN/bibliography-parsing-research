package ru.ssau.bibliography;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;
import ru.ssau.bibliography.SharedCitationFormatter.Profile;
import ru.ssau.bibliography.research.ReferenceField;

/** Formats structured sources using an explicitly selected version of the rules and context. */
@Service
public final class CitationFormattingService {
  private final Clock clock;
  private final CitationFormatter configured;
  private final SharedCitationFormatter shared;

  public CitationFormattingService(Clock clock, CitationFormatter configured,
      SharedCitationFormatter shared) {
    this.clock = clock;
    this.configured = configured;
    this.shared = shared;
  }

  /** The schema version and the short-profile version are independent choices. */
  public sealed interface Rules permits ConfiguredRules, ShortRules {
    String standard();
    String version();
  }

  /** A snapshot of the administrator's selected schema, including its type templates. */
  public static final class ConfiguredRules implements Rules {
    private final JsonNode schema;

    public ConfiguredRules(JsonNode schema) {
      CitationFormatter.validateSchema(schema);
      this.schema = schema.deepCopy();
    }

    @Override public String standard() { return schema.path("id").asText(); }
    @Override public String version() { return schema.path("version").asText(); }

    /** A chapter uses the existing collection template and field names. */
    public String templateType(String sourceType) {
      return "book-chapter".equals(sourceType) ? "collection-article" : sourceType;
    }

    JsonNode configFor(String sourceType) {
      if (sourceType == null || !BibliographicSource.TYPES.contains(sourceType)) return null;
      return schema.path("types").get(templateType(sourceType));
    }
  }

  /** One of the two explicitly supported standards in shared-short-v1. */
  public record ShortRules(Profile profile) implements Rules {
    public ShortRules { Objects.requireNonNull(profile, "profile"); }
    public ShortRules(String standard) { this(Profile.parse(standard)); }
    @Override public String standard() { return profile.id(); }
    @Override public String version() { return SharedCitationFormatter.VERSION; }
  }

  /** The validation date is distinct from the selected network copy's access date. */
  public record Context(LocalDate date, String url, LocalDate accessDate, String hostingResource,
      String republicationNote, Boolean paginationPreserved, String accessNote) {
    public Context { Objects.requireNonNull(date, "date"); }
    public Context(LocalDate date) { this(date, "", null, "", "", null, ""); }

    private SharedCitationFormatter.Context forProfile(Profile profile) {
      return new SharedCitationFormatter.Context(profile, url, accessDate, hostingResource,
          republicationNote, paginationPreserved, accessNote);
    }
  }

  /** Invalid configured fields or an oversized short-profile context return null text.
   * Other issues in short rules can accompany a partial draft. */
  public record Result(String standard, String ruleVersion, String formatted,
      Map<String, String> issues, List<String> warnings) {
    public Result {
      issues = Map.copyOf(issues);
      warnings = List.copyOf(warnings);
    }
    public String status() { return issues.isEmpty() ? "FORMATTED" : "NEEDS_REVIEW"; }
  }

  public Context currentContext() { return new Context(LocalDate.now(clock)); }

  /** The common single-source entry point; no parser or network access is performed. */
  public Result format(BibliographicSource source, Rules rules, Context context) {
    return format(new SourceEnvelope(source), rules, context);
  }

  public Result format(SourceEnvelope source, Rules rules, Context context) {
    return format(source, rules, context, null);
  }

  /** Uses the same single-source entry point for every position, including duplicates. */
  public List<Result> formatList(List<BibliographicSource> sources, Rules rules, Context context) {
    Objects.requireNonNull(rules, "rules");
    Objects.requireNonNull(context, "context");
    return sources.stream().map(source -> format(source, rules, context)).toList();
  }

  /** An individual list entry may select its own standard and network context. */
  public record Entry(SourceEnvelope source, Rules rules, Context context) {
    public Entry {
      Objects.requireNonNull(source, "source");
      Objects.requireNonNull(rules, "rules");
      Objects.requireNonNull(context, "context");
    }
    public Entry(BibliographicSource source, Rules rules, Context context) {
      this(new SourceEnvelope(source), rules, context);
    }
  }

  public List<Result> formatList(List<Entry> entries) {
    return entries.stream().map(entry -> format(entry.source(), entry.rules(), entry.context())).toList();
  }

  /** Boundary for the existing 17-field API. The original type and page labels are significant. */
  SharedCitationFormatter.SourceResult formatLegacyProfile(Map<ReferenceField, String> fields,
      SharedCitationFormatter.Context input) {
    SourceEnvelope source = SourceAdapters.research(fields);
    var context = new Context(LocalDate.now(clock), input.url(), input.accessDate(),
        input.hostingResource(), input.republicationNote(), input.paginationPreserved(), input.accessNote());
    var rules = new ShortRules(input.profile());
    Result result = format(source, rules, context, fields);
    return new SharedCitationFormatter.SourceResult(source, new SharedCitationFormatter.Result(
        result.ruleVersion(), result.standard(), input.profile().label(), result.status(),
        result.formatted(), result.issues(), result.warnings(), input));
  }

  private Result format(SourceEnvelope source, Rules rules, Context context,
      Map<ReferenceField, String> legacyFields) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(rules, "rules");
    Objects.requireNonNull(context, "context");
    if (rules instanceof ConfiguredRules selected) {
      return formatConfigured(source, selected, context.date());
    }
    var selected = (ShortRules) rules;
    SharedCitationFormatter.Context profileContext;
    try {
      profileContext = context.forProfile(selected.profile());
    } catch (SharedCitationFormatter.ContextLengthException e) {
      return new Result(rules.standard(), rules.version(), null, e.issues(), List.of());
    }
    var result = legacyFields == null
        ? shared.formatSource(source, profileContext, context.date()).formatting()
        : shared.formatLegacySource(source, legacyFields, profileContext, context.date()).formatting();
    return new Result(rules.standard(), rules.version(), result.formatted(), result.issues(), result.warnings());
  }

  private Result formatConfigured(SourceEnvelope source, ConfiguredRules rules, LocalDate date) {
    JsonNode config = rules.configFor(source.source().sourceType());
    if (config == null) return new Result(rules.standard(), rules.version(), null,
        Map.of("source_type", "Выберите существующий тип источника"), List.of());
    try {
      String text = configured.formatSource(config, source, date).formatted();
      return new Result(rules.standard(), rules.version(), text, Map.of(), List.of());
    } catch (ApiProblem problem) {
      if (problem.status() != 400 || !(problem.body().get("fields") instanceof Map<?, ?> errors))
        throw problem;
      Map<String, String> issues = new LinkedHashMap<>();
      errors.forEach((field, message) -> issues.put((String) field, (String) message));
      return new Result(rules.standard(), rules.version(), null, issues, List.of());
    }
  }
}
