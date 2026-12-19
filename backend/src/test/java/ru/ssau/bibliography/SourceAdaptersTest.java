package ru.ssau.bibliography;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static ru.ssau.bibliography.research.ReferenceField.*;

import com.fasterxml.jackson.databind.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.ssau.bibliography.SharedCitationFormatter.*;
import ru.ssau.bibliography.research.ReferenceField;

class SourceAdaptersTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final JsonNode SCHEMA = schema();
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-01T10:00:00Z"), ZoneOffset.UTC);
  private final CitationFormatter manual = new CitationFormatter(CLOCK);
  private final SharedCitationFormatter shared = new SharedCitationFormatter(CLOCK);

  private static JsonNode schema() {
    try (var stream = SourceAdaptersTest.class.getResourceAsStream("/gost705.json")) {
      return JSON.readTree(stream);
    } catch (Exception e) { throw new IllegalStateException(e); }
  }

  private Map<String, String> fixture(String type) {
    Map<String, String> values = new LinkedHashMap<>();
    for (JsonNode field : SCHEMA.path("types").path(type).path("fields")) {
      String name = field.path("name").asText();
      String value = switch (name) {
        case "year" -> "2024";
        case "authors", "author" -> "Иванов И. И.; Петров П. П.";
        case "authorFull" -> "Иванов Иван Иванович";
        case "specialtyCode" -> "05.13.10";
        case "pages" -> Set.of("book", "thesis", "abstract").contains(type) ? "156" : "11–19";
        case "isbn" -> "9780140328721";
        case "doi" -> "10.1000/test";
        case "url" -> "https://example.test/кириллица?q=1#part";
        default -> switch (field.path("type").asText()) {
          case "date" -> "2026-10-30";
          case "select" -> field.path("options").get(0).asText();
          default -> name + "_значение";
        };
      };
      values.put(name, value);
    }
    return values;
  }

  @ParameterizedTest
  @ValueSource(strings = {"book", "journal-article", "collection-article", "thesis", "abstract",
      "patent", "regulation", "internet-resource"})
  void everyManualFieldSurvivesAndFormatterOutputStaysCompatible(String type) {
    var config = SCHEMA.path("types").path(type);
    Map<String, String> input = fixture(type);
    var source = SourceAdapters.manual(type, JSON.valueToTree(input), config);
    assertThat(SourceAdapters.manualView(source.source(), config)).isEqualTo(input);
    var result = manual.formatSource(config, source);
    assertThat(result.source()).isSameAs(source);
    assertThat(result.formatted()).isEqualTo(manual.format(config, JSON.valueToTree(input)));
    assertThat(SourceAdapters.manualView(result.source().source(), config)).isEqualTo(input);
    if (Set.of("thesis", "abstract").contains(type)) {
      assertThat(result.formatted()).contains("05.13.10", "канд. техн.", "Иванов Иван Иванович");
      assertThat(source.source().fields()).containsEntry("authorFull", "Иванов Иван Иванович");
    }
  }

  @Test
  void researchMapsAllSeventeenFieldsWithoutRewritingAuthorsOrInvalidPredictions() {
    Map<ReferenceField, String> fields = new EnumMap<>(ReferenceField.class);
    for (var field : ReferenceField.values()) fields.put(field, field.name() + "_маркер");
    fields.put(DOCUMENT_TYPE, "Книга");
    fields.put(PAGE_MEANING, "Указатель страниц");
    fields.put(ACCESS_DATE, "31.10.2026");
    fields.put(AUTHORS, "Организация | Иванов Иван Иванович | [и др.]");
    var source = SourceAdapters.research(fields);
    assertThat(source.source().sourceType()).isEqualTo("book");
    assertThat(source.source().fields()).containsEntry("accessDate", "2026-10-31")
        .containsEntry("pageMeaning", "locator").containsEntry("year", "YEAR_маркер")
        .containsEntry("authors", fields.get(AUTHORS));
    var view = SourceAdapters.researchView(source);
    assertThat(view.unrepresented()).isEmpty();
    Map<ReferenceField, String> expected = new EnumMap<>(fields);
    expected.put(DOCUMENT_TYPE, "book"); expected.put(ACCESS_DATE, "2026-10-31");
    assertThat(view.fields()).isEqualTo(expected);
    assertThat(source.diagnostics()).anyMatch(d -> d.path().equals("fields.year"));
  }

  @ParameterizedTest
  @CsvSource({
    "book, Книга, Сетевая книга",
    "book-chapter, Раздел книги, Глава книги",
    "journal-article, Статья из журнала, Сетевая журнальная статья",
    "newspaper-article, Газетная публикация, Газетная публикация",
    "collection-article, Статья из сборника, Материал сборника",
    "thesis, Диссертация, Диссертация",
    "abstract, Автореферат, Автореферат диссертации",
    "patent, Патент, Патент",
    "regulation, Нормативный акт, Закон",
    "standard, Стандарт, Стандарт",
    "internet-resource, Интернет-ресурс, website"
  })
  void resolvesCanonicalCodesAndExplicitLabels(String code, String first, String second) {
    for (String label : List.of(code, first, second)) {
      var source = SourceAdapters.research(Map.of(DOCUMENT_TYPE, " " + label + " "));
      assertThat(source.source().sourceType()).isEqualTo(code);
      assertThat(source.legacyRemainder()).isNull();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"Сетевой документ", "  Неизвестный\u00a0 тип  "})
  void unknownResearchTypeAndPageMeaningAreRetainedWithoutFalseClassification(String label) {
    var fields = Map.of(DOCUMENT_TYPE, label, PAGE_MEANING, "Не определено",
        PAGES, "45", ACCESS_DATE, "2026-02-30", TITLE, "Заглавие",
        DOI, "10.1000/item", URL, "https://example.test");
    var source = SourceAdapters.research(fields);
    assertThat(source.source().sourceType()).isNull();
    assertThat(source.source().fields()).doesNotContainKey("pageMeaning")
        .containsEntry("pages", "45").containsEntry("accessDate", "2026-02-30");
    assertThat(source.legacyRemainder().fields()).containsEntry("DOCUMENT_TYPE", label)
        .containsEntry("PAGE_MEANING", "Не определено");
    assertThat(SourceAdapters.researchView(source).fields()).isEqualTo(fields);
    assertThat(source.diagnostics()).anyMatch(d -> d.path().equals("fields.accessDate"));
  }

  @Test
  void fullFormatterInputKeepsThesisAndExplicitlyReportsUnsupportedFields() {
    var source = SourceAdapters.manual("thesis", fixture("thesis"));
    var result = shared.formatSource(source, new Context(Profile.GOST705, "", null));
    assertThat(result.source()).isSameAs(source);
    assertThat(result.source().source().fields()).containsEntry("specialtyCode", "05.13.10")
        .containsEntry("degree", "канд. техн.").containsEntry("authorFull", "Иванов Иван Иванович");
    assertThat(SourceAdapters.researchView(source).unrepresented())
        .containsExactlyInAnyOrder("degree", "specialtyCode", "authorFull");
    assertThat(result.formatting().status()).isEqualTo("NEEDS_REVIEW");
    assertThat(result.formatting().issues()).containsKeys("fields.degree", "fields.specialtyCode");
  }

  @Test
  void sourceContextAndGoldStaySeparateAndFormattingDoesNotMutateSource() {
    var source = new SourceEnvelope(new BibliographicSource("book", Map.of(
        "title", "Книга", "year", "2024", "city", "М.", "publisher", "Издатель",
        "url", "https://extracted.test", "accessDate", "2000-01-01")));
    var context = new Context(Profile.GOST108, "https://selected.test", LocalDate.of(2026, 10, 31));
    var result = shared.formatSource(source, context);
    assertThat(result.formatting().formatted()).contains("https://selected.test", "31.10.2026")
        .doesNotContain("extracted.test", "2000");
    assertThat(result.source()).isSameAs(source);
    assertThat(source.source().fields()).containsEntry("url", "https://extracted.test");
    for (String forbidden : List.of("expectedFields", "expectedCitation", "split", "context"))
      assertThatThrownBy(() -> new BibliographicSource("book", Map.of(forbidden, "gold")))
          .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void absenceAndInvalidJsonTypesKeepLegacyManualContract() {
    var config = SCHEMA.path("types").path("book");
    var empty = SourceAdapters.manual("book", JSON.createObjectNode(), config);
    assertThat(empty.source().fields()).isEmpty();
    assertThatThrownBy(() -> manual.formatSource(config, empty)).isInstanceOf(ApiProblem.class);
    for (String json : List.of("{\"title\":null}", "{\"title\":[]}", "{\"title\":true}",
        "{\"title\":{}}", "{\"title\":1.5}", "{\"unexpected\":\"x\"}")) {
      assertThatThrownBy(() -> SourceAdapters.manual("book", JSON.readTree(json), config))
          .isInstanceOf(ApiProblem.class);
    }
    var integral = JSON.createObjectNode().put("pages", 12);
    assertThat(SourceAdapters.manual("book", integral, config).source().fields())
        .containsEntry("pages", "12");
    Map<ReferenceField, String> research = new EnumMap<>(ReferenceField.class);
    research.put(TITLE, null); research.put(YEAR, "  ");
    assertThat(SourceAdapters.research(research).source().fields()).isEmpty();
    assertThatThrownBy(() -> SourceAdapters.manual("book", Map.of("author", "A", "authors", "B")))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Conflicting aliases");
  }

  @Test
  void sourceAndViewsAreImmutableAndPagesHaveExplicitMeaning() {
    var fields = new HashMap<>(Map.of("title", "До", "pages", "45"));
    var source = new SourceEnvelope(new BibliographicSource("book", fields));
    fields.put("title", "После");
    assertThat(source.source().fields()).containsEntry("title", "До").doesNotContainKey("pageMeaning");
    assertThat(source.diagnostics()).anyMatch(d -> d.path().equals("fields.pageMeaning"));
    assertThatThrownBy(() -> source.source().fields().put("title", "После"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> new BibliographicSource("book", Map.of("pageMeaning", "guess")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void legacySharedAliasesAndInvalidValuesKeepTheirOriginalPolicy() {
    for (String type : List.of("internet-resource", "patent", "Раздел книги", "Стандарт")) {
      var result = shared.format(Map.of(TITLE, "Название", DOCUMENT_TYPE, type),
          new Context(Profile.GOST705, "", null));
      assertThat(result.issues()).containsKey("DOCUMENT_TYPE");
    }
    var result = shared.format(Map.of(TITLE, "Название", DOCUMENT_TYPE, "Книга", YEAR, "bad"),
        new Context(Profile.GOST705, "", null));
    assertThat(result.issues()).containsKey("YEAR");
  }

  @Test
  void crossrefBookKeepsDoiInternallyButLegacyFieldsStayTheSame() throws Exception {
    var client = mock(MetadataClient.class);
    when(client.get(any())).thenReturn(JSON.readTree("""
      {"message":{"type":"book","title":["Книга"],"publisher":"Наука",
      "publisher-location":"Самара","issued":{"date-parts":[[2024]]},
      "author":[{"family":"Иванов","given":"Иван"}]}}
      """));
    var imported = new MetadataImporter(client, "").importReference("10.1000/book");
    assertThat(imported.source().source().fields()).containsEntry("doi", "10.1000/book");
    assertThat(imported.fields()).doesNotContainKey("doi");
    assertThat(imported.source().origin().provider()).isEqualTo("Crossref");
    assertThat(SourceAdapters.importView(imported, SCHEMA.path("types").path("book")))
        .isEqualTo(imported.fields());
    var response = controller(new MetadataImporter(client, "")).importReference(
        JSON.readTree("{\"identifier\":\"10.1000/book\"}"));
    assertThat(response).containsOnlyKeys("title", "source_type", "template_type", "fields", "provider", "source_url",
        "identifier", "standard", "version", "formatted", "errors", "warnings");
    assertThat(response.get("fields")).isEqualTo(imported.fields());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "11-19"})
  void crossrefArticleNumberIsNotPaginationEvenWithLegacyFallback(String page) throws Exception {
    var client = mock(MetadataClient.class);
    var message = JSON.createObjectNode(); message.put("type", "journal-article");
    message.putArray("title").add("Статья"); message.put("article-number", "e01234");
    message.put("page", page);
    when(client.get(any())).thenReturn(JSON.createObjectNode().set("message", message));
    var imported = new MetadataImporter(client, "").importReference("10.1000/article");
    var source = imported.source();
    assertThat(source.source().fields()).containsEntry("articleNumber", "e01234");
    if (page.isEmpty()) assertThat(source.source().fields()).doesNotContainKeys("pages", "pageMeaning");
    else assertThat(source.source().fields()).containsEntry("pages", page)
        .containsEntry("pageMeaning", "locator");
    var config = SCHEMA.path("types").path("journal-article");
    assertThat(SourceAdapters.importView(imported, config)).isEqualTo(imported.fields());
    var formatted = shared.formatSource(source, new Context(Profile.GOST705, "", null));
    assertThat(formatted.source()).isSameAs(source);
    assertThat(formatted.formatting().formatted()).doesNotContain("С. e01234");
    assertThat(formatted.formatting().issues()).containsKey("fields.articleNumber");
  }

  @Test
  void openLibraryKeepsTotalPagesAndDoesNotTreatProviderUrlAsSelectedContext() throws Exception {
    var client = mock(MetadataClient.class);
    when(client.get(any())).thenReturn(JSON.readTree("""
      {"ISBN:9780140328721":{"title":"Книга","number_of_pages":240,"publish_date":"2024"}}
      """));
    var imported = new MetadataImporter(client, "").importReference("9780140328721");
    assertThat(imported.source().source().fields()).containsEntry("pages", "240")
        .containsEntry("pageMeaning", "extent").doesNotContainKey("url");
  }

  private CitationController controller(MetadataImporter importer) {
    var service = mock(StandardService.class);
    var standard = new CitationStandard();
    standard.key = "gost-7-0-5-2008"; standard.version = "1.0.0"; standard.schema = SCHEMA;
    when(service.current()).thenReturn(standard);
    return new CitationController(service, manual, importer, JSON);
  }
}
