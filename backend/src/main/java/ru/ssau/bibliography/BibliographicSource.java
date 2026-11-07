package ru.ssau.bibliography;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;

/** Versioned internal source. Profile, selected network context and research gold never belong here. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BibliographicSource(
    String modelVersion, String sourceType, Map<String, String> fields) {
  public static final String VERSION = "citation-source-v1";
  // Classification aliases and the subset accepted by the original short formatter.
  private record TypeAliases(Set<String> legacyProfile, Set<String> classificationOnly) {}

  private static final Map<String, TypeAliases> TYPE_REGISTRY = Map.ofEntries(
      Map.entry("book", new TypeAliases(Set.of("book", "книга", "сетевая книга"), Set.of())),
      Map.entry("book-chapter", new TypeAliases(Set.of(), Set.of("глава книги", "раздел книги"))),
      Map.entry("journal-article", new TypeAliases(
          Set.of("journal-article", "журнальная статья", "статья из журнала", "сетевая журнальная статья"),
          Set.of())),
      Map.entry("newspaper-article", new TypeAliases(Set.of(), Set.of("газетная публикация"))),
      Map.entry("collection-article", new TypeAliases(
          Set.of("collection-article", "материал сборника", "статья из сборника"),
          Set.of("proceedings-article"))),
      Map.entry("thesis", new TypeAliases(Set.of("thesis", "диссертация"), Set.of())),
      Map.entry("abstract", new TypeAliases(
          Set.of("abstract", "автореферат", "автореферат диссертации"), Set.of())),
      Map.entry("patent", new TypeAliases(Set.of(), Set.of("патент"))),
      Map.entry("regulation", new TypeAliases(
          Set.of("regulation", "нормативный документ", "нормативный акт", "закон"), Set.of())),
      Map.entry("standard", new TypeAliases(Set.of(), Set.of("стандарт"))),
      Map.entry("internet-resource", new TypeAliases(
          Set.of("website", "сайт", "электронный ресурс", "сетевой ресурс"), Set.of("интернет-ресурс"))));

  public static final Set<String> TYPES = TYPE_REGISTRY.keySet();
  public static final Set<String> FIELDS =
      Set.of("authors", "authorFull", "title", "containerTitle", "year", "volume", "issue",
          "pages", "pageMeaning", "articleNumber", "city", "publisher", "edition", "isbn",
          "doi", "edn", "url", "accessDate", "degree", "specialtyCode", "country",
          "patentNumber", "publishDate", "regulationType", "approvalDate", "number");

  /** Resolve only an explicit document label or canonical code; null means unresolved. */
  public static String resolveType(String label) {
    return resolveType(label, false);
  }

  /** Preserve the exact set of aliases accepted by shared-short-v1. */
  static String resolveLegacyProfileType(String label) {
    return resolveType(label, true);
  }

  private static String resolveType(String label, boolean legacyProfile) {
    if (label == null) return null;
    String normalized = label.replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    if (!legacyProfile && TYPES.contains(normalized)) return normalized;
    for (var entry : TYPE_REGISTRY.entrySet()) {
      TypeAliases aliases = entry.getValue();
      if (aliases.legacyProfile().contains(normalized)
          || (!legacyProfile && aliases.classificationOnly().contains(normalized)))
        return entry.getKey();
    }
    return null;
  }

  public BibliographicSource {
    if (!VERSION.equals(modelVersion)) throw new IllegalArgumentException("Unknown source version");
    if (sourceType != null && !TYPES.contains(sourceType))
      throw new IllegalArgumentException("Unknown source type: " + sourceType);
    Objects.requireNonNull(fields, "fields");
    Map<String, String> copy = new LinkedHashMap<>();
    fields.forEach((name, value) -> {
      if (!FIELDS.contains(name)) throw new IllegalArgumentException("Unknown source field: " + name);
      if (value != null && !value.isBlank()) copy.put(name, value);
    });
    String meaning = copy.get("pageMeaning");
    if (meaning != null && !Set.of("extent", "locator").contains(meaning))
      throw new IllegalArgumentException("Unknown page meaning: " + meaning);
    fields = Collections.unmodifiableMap(copy);
  }

  public BibliographicSource(String sourceType, Map<String, String> fields) {
    this(VERSION, sourceType, fields);
  }
}
