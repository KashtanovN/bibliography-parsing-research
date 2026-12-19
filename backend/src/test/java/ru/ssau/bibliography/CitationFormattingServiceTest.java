package ru.ssau.bibliography;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.ssau.bibliography.CitationFormattingService.*;
import ru.ssau.bibliography.SharedCitationFormatter.Profile;

class CitationFormattingServiceTest {
  private static final LocalDate DATE = LocalDate.of(2026, 10, 27);
  private static final Context PRINT = new Context(DATE);
  private static final Context NETWORK =
      new Context(DATE, "https://example.test/selected", DATE, "", "", null, "");

  private static final ConfiguredRules CONFIGURED = new ConfiguredRules(FormatterTest.SCHEMA);
  private static final ShortRules SHORT_705 = new ShortRules(Profile.GOST705);
  private static final ShortRules SHORT_108 = new ShortRules(Profile.GOST108);

  private static final BibliographicSource BOOK = new BibliographicSource("book", Map.of(
      "authors", "Иванов И. И.", "title", "Книга", "city", "Самара",
      "publisher", "Наука", "year", "2024", "pages", "200", "pageMeaning", "extent"));
  private static final BibliographicSource ARTICLE = new BibliographicSource("journal-article",
      Map.of("authors", "Иванов И. И.", "title", "Статья", "containerTitle", "Вестник",
          "year", "2024", "volume", "12", "issue", "3", "pages", "10–20",
          "pageMeaning", "locator"));
  private static final BibliographicSource WEBSITE = new BibliographicSource("internet-resource",
      Map.of("title", "Пример", "url", "https://example.test/source", "accessDate", "2024-03-02"));
  private static final BibliographicSource INCOMPLETE =
      new BibliographicSource("book", Map.of("title", "Неполные сведения"));

  private final CitationFormattingService service = new CitationFormattingService(
      FormatterTest.CLOCK, FormatterTest.FORMATTER, new SharedCitationFormatter(FormatterTest.CLOCK));

  static Stream<Arguments> completeExamples() {
    String networkEnd = " — URL: https://example.test/selected (дата обращения: 27.10.2026).";
    String shortBook = "Иванов, И. И. Книга. — Самара : Наука, 2024. — 200 с.";
    String shortArticle = "Иванов, И. И. Статья // Вестник. — 2024. — Т. 12. — № 3. — С. 10–20.";
    return Stream.of(
        Arguments.of(BOOK, CONFIGURED, PRINT,
            "Иванов И. И. Книга. — Самара : Наука, 2024. — 200 с."),
        Arguments.of(ARTICLE, CONFIGURED, PRINT,
            "Иванов И. И. Статья // Вестник. — 2024. — Т. 12, № 3. — С. 10–20."),
        Arguments.of(WEBSITE, CONFIGURED, PRINT,
            "Пример [Электронный ресурс]. — URL: https://example.test/source (дата обращения: 02.03.2024)."),
        Arguments.of(BOOK, SHORT_705, PRINT, shortBook),
        Arguments.of(ARTICLE, SHORT_705, PRINT, shortArticle),
        Arguments.of(BOOK, SHORT_108, NETWORK, shortBook + networkEnd),
        Arguments.of(ARTICLE, SHORT_108, NETWORK, shortArticle + networkEnd),
        Arguments.of(WEBSITE, SHORT_108, NETWORK, "Пример : сайт." + networkEnd));
  }

  @ParameterizedTest
  @MethodSource("completeExamples")
  void preservesEachRulesetTextAndVersion(BibliographicSource source, Rules rules,
      Context context, String expected) {
    Result result = service.format(source, rules, context);
    assertThat(result.formatted()).isEqualTo(expected);
    assertThat(result.issues()).isEmpty();
    assertThat(result.status()).isEqualTo("FORMATTED");
    assertThat(result.standard()).isEqualTo(rules == SHORT_108
        ? "gost-7-0-108-2022" : "gost-7-0-5-2008");
    assertThat(result.ruleVersion()).isEqualTo(rules == CONFIGURED ? "1.0.0" : "shared-short-v1");
    assertThat(service.format(new SourceEnvelope(source), rules, context)).isEqualTo(result);
    assertThat(service.formatList(List.of(source), rules, context)).containsExactly(result);
  }

  @Test
  void validatesIncompleteAndUnsupportedTypesAccordingToChosenRules() {
    Result configured = service.format(INCOMPLETE, CONFIGURED, PRINT);
    assertThat(configured.status()).isEqualTo("NEEDS_REVIEW");
    assertThat(configured.formatted()).isNull();
    assertThat(configured.issues()).containsOnlyKeys("authors", "city", "publisher", "year");

    Result shortBook = service.format(INCOMPLETE, SHORT_705, PRINT);
    assertThat(shortBook.status()).isEqualTo("NEEDS_REVIEW");
    assertThat(shortBook.formatted()).isEqualTo("Неполные сведения.");
    assertThat(shortBook.issues()).containsKeys("YEAR");

    Result website = service.format(WEBSITE, SHORT_705, PRINT);
    assertThat(website.status()).isEqualTo("NEEDS_REVIEW");
    assertThat(website.issues()).containsKey("profile");

    for (String type : Arrays.asList(null, "newspaper-article")) {
      var source = new BibliographicSource(type, Map.of("title", "Источник"));
      assertThat(service.format(source, CONFIGURED, PRINT).issues()).containsOnlyKeys("source_type");
      assertThat(service.format(source, CONFIGURED, PRINT).formatted()).isNull();
      assertThat(service.format(source, SHORT_705, PRINT).issues()).containsKey("DOCUMENT_TYPE");
    }
    assertThatThrownBy(() -> new BibliographicSource("unknown", Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ShortRules("APA"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void listsPreserveOrderDuplicatesTextIssuesAndWarnings() {
    var invalid = new BibliographicSource("book", Map.of());
    for (Rules rules : List.of(CONFIGURED, SHORT_705, SHORT_108)) {
      Context context = rules == SHORT_108 ? NETWORK : PRINT;
      List<BibliographicSource> sources = List.of(ARTICLE, invalid, WEBSITE, BOOK, ARTICLE);
      Result article = service.format(ARTICLE, rules, context);
      Result incomplete = service.format(invalid, rules, context);
      Result website = service.format(WEBSITE, rules, context);
      Result book = service.format(BOOK, rules, context);
      assertThat(incomplete.issues()).isNotEmpty();
      if (rules == SHORT_108) assertThat(article.warnings()).isNotEmpty();
      assertThat(service.formatList(sources, rules, context))
          .containsExactly(article, incomplete, website, book, article);
      assertThat(service.formatList(List.of(), rules, context)).isEmpty();
    }
    assertThat(service.formatList(List.<Entry>of())).isEmpty();
  }

  @Test
  void entriesUseTheirOwnRulesAndContextsIncludingPaginationAndDiagnostics() {
    var withoutPages = new Context(DATE, "https://example.test/other",
        DATE.minusDays(1), "Библиотека", "Электронная копия", false, "По подписке");
    var invalidDate = new Context(DATE.minusDays(1), NETWORK.url(), DATE, "", "", null, "");
    var sourceWithExtraField = new SourceEnvelope(new BibliographicSource("journal-article",
        Map.of("title", "Статья", "articleNumber", "e01234")));
    var entries = List.of(new Entry(BOOK, CONFIGURED, PRINT), new Entry(BOOK, SHORT_108, NETWORK),
        new Entry(BOOK, SHORT_108, withoutPages), new Entry(BOOK, SHORT_108, invalidDate),
        new Entry(sourceWithExtraField, SHORT_705, PRINT), new Entry(BOOK, SHORT_705, NETWORK));
    var results = service.formatList(entries);
    for (int i = 0; i < entries.size(); i++) {
      var entry = entries.get(i);
      assertThat(results.get(i)).isEqualTo(service.format(entry.source(), entry.rules(), entry.context()));
    }
    assertThat(results.get(1).formatted()).contains("200 с.", "27.10.2026");
    assertThat(results.get(2).formatted()).doesNotContain("200 с.").contains(
        "https://example.test/other", "26.10.2026", "Библиотека", "Электронная копия", "По подписке");
    assertThat(results.get(2).warnings()).anyMatch(warning -> warning.contains("Пагинация"));
    assertThat(results.get(3).issues()).containsKey("context.accessDate");
    assertThat(results.get(3).formatted()).doesNotContain("27.10.2026");
    assertThat(results.get(4).issues()).containsKey("fields.articleNumber");
    assertThat(results.get(4).formatted()).doesNotContain("e01234");
    assertThat(results.get(5).warnings()).anyMatch(warning -> warning.contains("Сетевой контекст"));
    assertThat(results.get(5).formatted()).doesNotContain("https://");
  }

  @Test
  void explicitDateControlsYearAndAccessDateIndependentlyOfClock() {
    assertThat(service.currentContext()).isEqualTo(PRINT);
    var fields = new LinkedHashMap<>(BOOK.fields());
    fields.put("year", "2033");
    var futureBook = new BibliographicSource("book", fields);
    var futureDate = LocalDate.of(2028, 1, 1);
    assertThat(service.format(futureBook, CONFIGURED, PRINT).issues()).containsKey("year");
    assertThat(service.format(futureBook, SHORT_705, PRINT).issues()).containsKey("YEAR");
    for (Rules rules : List.of(CONFIGURED, SHORT_705)) {
      Result accepted = service.format(futureBook, rules, new Context(futureDate));
      assertThat(accepted.issues()).isEmpty();
      assertThat(accepted.formatted()).contains("2033");
    }

    var site = new BibliographicSource("internet-resource", Map.of("title", "Сайт",
        "url", "https://example.test/source", "accessDate", futureDate.toString()));
    assertThat(service.format(site, CONFIGURED, PRINT).issues()).containsKey("accessDate");
    assertThat(service.format(site, CONFIGURED, new Context(futureDate)).formatted())
        .contains("01.01.2028");
    Context networkFuture = new Context(futureDate, NETWORK.url(), futureDate, "", "", null, "");
    var accepted = service.format(site, SHORT_108, networkFuture);
    assertThat(accepted.issues()).isEmpty();
    assertThat(accepted.formatted()).contains("01.01.2028");
    Context networkBefore = new Context(futureDate.minusDays(1), NETWORK.url(), futureDate,
        "", "", null, "");
    var rejected = service.format(site, SHORT_108, networkBefore);
    assertThat(rejected.issues()).containsKey("context.accessDate");
    assertThat(rejected.formatted()).doesNotContain("01.01.2028");
  }

  @Test
  void configuredSchemaIsAValidatedSnapshotAndSelectsTemplatesByType() {
    var schema = (ObjectNode) FormatterTest.SCHEMA.deepCopy();
    schema.put("version", "2.0-test");
    var firstPart = (ObjectNode) schema.path("types").path("book").path("parts").get(0);
    firstPart.put("prefix", "Пересмотрено: ");
    var selected = new ConfiguredRules(schema);
    firstPart.put("prefix", "Другая настройка: ");
    schema.put("version", "2.1-test");
    assertThat(service.format(BOOK, selected, PRINT).formatted()).startsWith("Пересмотрено: ");
    assertThat(service.format(BOOK, selected, PRINT).ruleVersion()).isEqualTo("2.0-test");
    assertThat(service.format(BOOK, new ConfiguredRules(schema), PRINT).formatted())
        .startsWith("Другая настройка: ");
    assertThat(service.format(BOOK, SHORT_705, PRINT).ruleVersion()).isEqualTo("shared-short-v1");

    var chapter = new BibliographicSource("book-chapter", Map.of("authors", "Иванов И. И.",
        "title", "Глава", "containerTitle", "Сборник", "city", "Самара", "publisher", "Наука",
        "year", "2024", "pages", "10–20", "pageMeaning", "locator"));
    var collection = new BibliographicSource("collection-article", chapter.fields());
    Result chapterResult = service.format(chapter, selected, PRINT);
    assertThat(chapterResult.status()).isEqualTo("FORMATTED");
    assertThat(chapterResult.formatted()).contains("// Сборник.");
    assertThat(chapterResult).isEqualTo(service.format(collection, selected, PRINT));

    ((ObjectNode) schema.get("types")).remove("book");
    assertThat(service.format(BOOK, new ConfiguredRules(schema), PRINT).issues())
        .containsOnlyKeys("source_type");
    schema.remove("types");
    assertThatThrownBy(() -> new ConfiguredRules(schema)).isInstanceOf(IllegalArgumentException.class);
  }

  static ObjectNode schemaWithArticleNumber(boolean pagesRequired) {
    var schema = (ObjectNode) FormatterTest.SCHEMA.deepCopy();
    schema.put("version", "2.1-number-test");
    var article = (ObjectNode) schema.path("types").path("journal-article");
    article.path("fields").forEach(field -> {
      if ("pages".equals(field.path("name").asText()))
        ((ObjectNode) field).put("required", pagesRequired);
    });
    article.withArray("fields").addObject()
        .put("name", "articleNumber").put("type", "text").put("label", "Номер статьи")
        .put("required", false);
    article.withArray("parts").addObject().put("prefix", "— Ст. ").put("suffix", ".")
        .putArray("fields").add("articleNumber");
    return schema;
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void explicitArticleNumberTemplateKeepsPagesIndependent(boolean pagesRequired) {
    var rules = new ConfiguredRules(schemaWithArticleNumber(pagesRequired));
    var fields = new LinkedHashMap<>(ARTICLE.fields());
    fields.put("articleNumber", "e01234");
    var both = new BibliographicSource("journal-article", fields);
    fields.remove("pages");
    fields.remove("pageMeaning");
    var numberOnly = new BibliographicSource("journal-article", fields);
    String heading = "Иванов И. И. Статья // Вестник. — 2024. — Т. 12, № 3.";

    var numbered = service.format(numberOnly, rules, PRINT);
    if (pagesRequired) {
      assertThat(numbered.status()).isEqualTo("NEEDS_REVIEW");
      assertThat(numbered.formatted()).isNull();
      assertThat(numbered.issues()).containsOnly(entry("pages", "Заполните обязательное поле"));
    } else {
      assertThat(numbered.status()).isEqualTo("FORMATTED");
      assertThat(numbered.issues()).isEmpty();
      assertThat(numbered.formatted()).isEqualTo(heading + " — Ст. e01234.");
    }
    var bothResult = service.format(both, rules, PRINT);
    assertThat(bothResult.issues()).isEmpty();
    assertThat(bothResult.formatted()).isEqualTo(heading + " — С. 10–20. — Ст. e01234.");
    var pagesOnly = service.format(ARTICLE, rules, PRINT);
    assertThat(pagesOnly.issues()).isEmpty();
    assertThat(pagesOnly.formatted()).isEqualTo(heading + " — С. 10–20.");
    assertThat(service.formatList(List.of(both, numberOnly, ARTICLE, numberOnly), rules, PRINT))
        .containsExactly(bothResult, numbered, pagesOnly, numbered);

    var legacyNumber = service.format(numberOnly, CONFIGURED, PRINT);
    var legacyBoth = service.format(both, CONFIGURED, PRINT);
    assertThat(legacyNumber.status()).isEqualTo("FORMATTED");
    assertThat(legacyNumber.formatted()).isEqualTo(heading + " — С. e01234.");
    assertThat(legacyBoth.formatted()).isEqualTo(heading + " — С. 10–20.");
    assertThat(service.formatList(List.of(numberOnly, both), CONFIGURED, PRINT))
        .containsExactly(legacyNumber, legacyBoth);
    assertThat(numberOnly.fields()).containsEntry("articleNumber", "e01234")
        .doesNotContainKeys("pages", "pageMeaning");
    assertThat(both.fields()).containsEntry("articleNumber", "e01234").containsEntry("pages", "10–20");
  }

  @ParameterizedTest
  @ValueSource(ints = {4000, 4001})
  void longAccessNoteIsValidatedPerListEntryAfterNormalization(int length) {
    String note = "x".repeat(length);
    var longContext = new Context(DATE, NETWORK.url(), DATE, "", "", null, "  " + note + "  ");
    var left = new Entry(ARTICLE, SHORT_108, NETWORK);
    var middle = new Entry(BOOK, SHORT_108, longContext);
    var right = new Entry(WEBSITE, SHORT_108, NETWORK);
    var results = service.formatList(List.of(left, middle, right));
    assertThat(results).hasSize(3);
    assertThat(results.get(0)).isEqualTo(service.format(left.source(), left.rules(), left.context()));
    assertThat(results.get(2)).isEqualTo(service.format(right.source(), right.rules(), right.context()));
    assertThat(results.get(0).status()).isEqualTo("FORMATTED");
    assertThat(results.get(2).status()).isEqualTo("FORMATTED");
    assertThat(results.get(0).formatted()).doesNotContain(note);
    assertThat(results.get(2).formatted()).doesNotContain(note);

    var result = results.get(1);
    assertThat(result).isEqualTo(service.format(BOOK, SHORT_108, longContext));
    assertThat(result.standard()).isEqualTo("gost-7-0-108-2022");
    assertThat(result.ruleVersion()).isEqualTo("shared-short-v1");
    if (length == 4000) {
      assertThat(result.status()).isEqualTo("FORMATTED");
      assertThat(result.issues()).isEmpty();
      assertThat(result.formatted()).endsWith("Режим доступа: " + note + ".");
    } else {
      assertThat(result.status()).isEqualTo("NEEDS_REVIEW");
      assertThat(result.issues()).containsOnly(entry("context.accessNote", "Слишком длинное значение контекста"));
      assertThat(result.formatted()).isNull();
      assertThat(result.warnings()).isEmpty();
    }
    assertThat(service.formatList(List.of(BOOK, BOOK), SHORT_108, longContext))
        .containsExactly(result, result);
  }

  @ParameterizedTest
  @EnumSource(Profile.class)
  void overlongContextReportsAllAffectedPathsAndLeavesConfiguredRulesUnchanged(Profile profile) {
    String longValue = "x".repeat(4001);
    var context = new Context(DATE, longValue, DATE, longValue, longValue, null, longValue);
    var rules = new ShortRules(profile);
    var result = service.format(BOOK, rules, context);
    String message = "Слишком длинное значение контекста";
    assertThat(result.issues()).containsOnly(
        entry("context.url", message), entry("context.hostingResource", message),
        entry("context.republicationNote", message), entry("context.accessNote", message));
    assertThat(result.status()).isEqualTo("NEEDS_REVIEW");
    assertThat(result.standard()).isEqualTo(profile.id());
    assertThat(result.ruleVersion()).isEqualTo("shared-short-v1");
    assertThat(result.formatted()).isNull();
    assertThat(result.warnings()).isEmpty();
    var configured = service.format(BOOK, CONFIGURED, PRINT);
    assertThat(service.formatList(List.of(new Entry(BOOK, CONFIGURED, context),
        new Entry(BOOK, rules, context), new Entry(BOOK, CONFIGURED, context))))
        .containsExactly(configured, result, configured);
  }
}
