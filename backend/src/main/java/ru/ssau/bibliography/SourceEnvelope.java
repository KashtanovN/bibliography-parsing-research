package ru.ssau.bibliography;

import java.util.*;

/** Internal operation value: the complete source survives every narrower formatter/UI view. */
public record SourceEnvelope(
    BibliographicSource source, Origin origin, List<Diagnostic> diagnostics,
    LegacyRemainder legacyRemainder) {
  public record Origin(String provider, String sourceUrl, String identifier) {}
  public record Diagnostic(String path, String code, String message) {}

  public record LegacyRemainder(String format, Map<String, String> fields) {
    public LegacyRemainder {
      if (!"research-fields-v1".equals(format))
        throw new IllegalArgumentException("Unknown legacy format");
      fields = Map.copyOf(fields);
      if (!Set.of("DOCUMENT_TYPE", "PAGE_MEANING").containsAll(fields.keySet()))
        throw new IllegalArgumentException("Only unresolved research type/page meaning may remain");
    }
  }

  public SourceEnvelope {
    Objects.requireNonNull(source, "source");
    diagnostics = List.copyOf(diagnostics);
  }

  public SourceEnvelope(BibliographicSource source, Origin origin, List<Diagnostic> diagnostics,
      Map<String, String> remainder) {
    this(source, origin, diagnostics, remainder.isEmpty() ? null
        : new LegacyRemainder("research-fields-v1", remainder));
  }

  public SourceEnvelope(BibliographicSource source) {
    this(source, null, SourceAdapters.diagnose(source), Map.of());
  }
}
