package ru.ssau.bibliography;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static ru.ssau.bibliography.research.ReferenceField.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.ssau.bibliography.SharedCitationFormatter.Context;
import ru.ssau.bibliography.SharedCitationFormatter.Profile;
import ru.ssau.bibliography.research.ReferenceField;

class FormattingProfileControllerTest {
  private final ObjectMapper json =
      new ObjectMapper()
          .findAndRegisterModules()
          .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
  private MockMvc mvc;
  private SharedCitationFormatter formatter;

  @BeforeEach
  void setup() {
    formatter =
        new SharedCitationFormatter(
            Clock.fixed(Instant.parse("2026-10-28T08:00:00Z"), ZoneId.of("Europe/Samara")));
    mvc =
        MockMvcBuilders.standaloneSetup(new FormattingProfileController(formatter))
            .setControllerAdvice(new ApiExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .build();
  }

  @Test
  void exposesTwoProfilesAndSharedFieldContract() throws Exception {
    mvc.perform(get("/api/formatting-profiles/"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.profiles.length()").value(2))
        .andExpect(jsonPath("$.fields.length()").value(17));
  }

  @Test
  void formatsNetworkResourceAndReturnsExplicitContext() throws Exception {
    var body =
        Map.of(
            "profile",
            "gost-7-0-108-2022",
            "fields",
            Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример"),
            "context",
            Map.of("url", "https://example.test", "accessDate", "2026-10-27"));
    mvc.perform(
            post("/api/format-profile/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andExpect(jsonPath("$.source_type").value("internet-resource"))
        .andExpect(
            jsonPath("$.formatted")
                .value("Пример : сайт. — URL: https://example.test (дата обращения: 27.10.2026)."))
        .andExpect(jsonPath("$.context.accessDate").value("2026-10-27"));
  }

  private org.springframework.test.web.servlet.ResultActions postProfile(
      String path, String profile, Object fields, ObjectNode context) throws Exception {
    return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsBytes(Map.of(
            "profile", profile, "fields", fields, "context", context))));
  }

  private ObjectNode websiteContext() {
    return json.createObjectNode().put("url", "https://example.test");
  }

  @ParameterizedTest
  @CsvSource({"2024-03-15,15.03.2024", "2026-10-27,27.10.2026",
      "2024-02-29,29.02.2024", "0001-01-01,01.01.0001"})
  void networkAccessDateUsesExplicitContextAndNotPredictedDate(String input, String display)
      throws Exception {
    var fields = Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример", "ACCESS_DATE", "2000-01-01");
    for (String path : List.of("/api/format-profile", "/api/format-profile/")) {
      postProfile(path, "gost-7-0-108-2022", fields, websiteContext().put("accessDate", input))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("FORMATTED"))
          .andExpect(jsonPath("$.context.accessDate").value(input))
          .andExpect(jsonPath("$.issues").isEmpty())
          .andExpect(jsonPath("$.formatted").value(
              "Пример : сайт. — URL: https://example.test (дата обращения: " + display + ")."));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"0000-01-01", "-0001-01-01", "+10000-01-01", "+2024-01-01",
      "2024-2-29", "29.02.2024", "2023-02-29", "2024-02-30", "2024-13-01",
      "٢٠٢٤-٠٣-١٥", "２０２４-０３-１５", " 2024-03-15", "2024-03-15 ",
      " 2024-03-15 ", " ", "\t", "\u00a0", "\u2003"})
  void bothShortProfilesRejectMalformedNonemptyAccessDates(String date) throws Exception {
    var fields = Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример");
    for (String path : List.of("/api/format-profile", "/api/format-profile/")) {
      for (String profile : List.of("gost-7-0-5-2008", "gost-7-0-108-2022")) {
        var result = postProfile(path, profile, fields, websiteContext().put("accessDate", date))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").isNotEmpty());
        if (Set.of("0000-01-01", "-0001-01-01", "+10000-01-01").contains(date)) {
          result.andExpect(jsonPath("$.detail").value(
              "Введите дату обращения в формате YYYY-MM-DD (год 0001–9999)"));
        }
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format-profile", "/api/format-profile/"})
  void networkAccessDateMissingOrFutureDoesNotUsePredictedOrCurrentDate(String path)
      throws Exception {
    var fields = Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример", "ACCESS_DATE", "2000-01-01");
    var context = websiteContext();
    for (var date : List.of(json.getNodeFactory().missingNode(), json.getNodeFactory().nullNode(),
        json.getNodeFactory().textNode(""))) {
      if (date.isMissingNode()) context.remove("accessDate");
      else context.set("accessDate", date);
      postProfile(path, "gost-7-0-108-2022", fields, context)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
          .andExpect(jsonPath("$['issues']['context.accessDate']").value(
              "Для принятого сетевого профиля нужна явная дата обращения"))
          .andExpect(jsonPath("$.context.accessDate").hasJsonPath())
          .andExpect(jsonPath("$.context.accessDate").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.formatted").value("Пример : сайт. — URL: https://example.test."));
    }
    postProfile(path, "gost-7-0-108-2022", fields, context.put("accessDate", "9999-12-31"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
        .andExpect(jsonPath("$['issues']['context.accessDate']").value(
            "Дата обращения не может быть в будущем"))
        .andExpect(jsonPath("$.context.accessDate").value("9999-12-31"))
        .andExpect(jsonPath("$.formatted").value("Пример : сайт. — URL: https://example.test."));
    for (var input : List.of(json.getNodeFactory().numberNode(20240315),
        json.getNodeFactory().booleanNode(true), json.createObjectNode(), json.createArrayNode())) {
      context.set("accessDate", input);
      postProfile(path, "gost-7-0-108-2022", fields, context)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.detail").value("Контекст должен содержать текстовые значения: accessDate"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format-profile", "/api/format-profile/"})
  void printProfileDoesNotUseValidOrFutureAccessDate(String path) throws Exception {
    var fields = Map.of("DOCUMENT_TYPE", "Журнальная статья", "TITLE", "Название статьи",
        "CONTAINER_TITLE", "Журнал", "YEAR", "2024");
    var context = json.createObjectNode();
    String citation = "Название статьи // Журнал. — 2024.";
    postProfile(path, "gost-7-0-5-2008", fields, context)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andExpect(jsonPath("$.formatted").value(citation))
        .andExpect(jsonPath("$.warnings").isEmpty());
    for (String date : List.of("2024-03-15", "2026-10-27", "9999-12-31")) {
      postProfile(path, "gost-7-0-5-2008", fields, context.put("accessDate", date))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("FORMATTED"))
          .andExpect(jsonPath("$.formatted").value(citation))
          .andExpect(jsonPath("$.warnings[0]").value(
              "Сетевой контекст не выводится в выбранном кратком профиле 7.0.5; профиль автоматически не менялся"));
    }
  }

  @ParameterizedTest
  @CsvSource({"Раздел книги, book-chapter", "Газетная публикация, newspaper-article",
      "Стандарт, standard", "Сетевой документ,"})
  void classifiesSourceWithoutChangingLegacyFormatting(String label, String code) throws Exception {
    var body = Map.of(
        "profile", "gost-7-0-5-2008",
        "fields", Map.of("DOCUMENT_TYPE", label, "TITLE", "Пример", "DOI", "10.1234/item"),
        "context", Map.of());
    mvc.perform(post("/api/format-profile/")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(body)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").hasJsonPath())
        .andExpect(jsonPath("$.source_type").value(org.hamcrest.Matchers.is(code)))
        .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
        .andExpect(jsonPath("$.issues.DOCUMENT_TYPE").exists())
        .andExpect(jsonPath("$.formatted").value("Пример."));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Материал  сборника", "Материал\u00a0сборника"})
  void classifiesTheSameWhitespaceVariantsAsTheLegacyProfile(String label) throws Exception {
    var body = Map.of(
        "profile", "gost-7-0-5-2008",
        "fields", Map.of("DOCUMENT_TYPE", label, "TITLE", "Статья",
            "CONTAINER_TITLE", "Сборник", "YEAR", "2024"),
        "context", Map.of());
    mvc.perform(post("/api/format-profile/")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(body)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value("collection-article"))
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andExpect(jsonPath("$.formatted").value("Статья // Сборник. — 2024."));
  }

  @ParameterizedTest
  @CsvSource({
      "GOST705, Книга, Общий объём, book, FORMATTED",
      "GOST108, Книга, Общий объём, book, FORMATTED",
      "GOST108, Книга, Неясно, book, NEEDS_REVIEW",
      "GOST108, Книга, , book, NEEDS_REVIEW",
      "GOST705, Раздел книги, Указатель страниц, book-chapter, NEEDS_REVIEW",
      "GOST108, Сетевой документ, Указатель страниц, , NEEDS_REVIEW",
      "GOST705, Материал  сборника, Указатель страниц, collection-article, FORMATTED"
  })
  void keepsFullLegacyResultAndAllSeventeenFieldNames(String profile, String label,
      String pageMeaning, String sourceType, String expectedStatus) throws Exception {
    var fields = new EnumMap<ReferenceField, String>(ReferenceField.class);
    fields.put(AUTHORS, "Иванов И. И. | Петров П. П.");
    fields.put(TITLE, "Пример");
    fields.put(CONTAINER_TITLE, "Издание");
    fields.put(YEAR, "2024");
    fields.put(VOLUME, "5");
    fields.put(ISSUE, "2");
    fields.put(PAGES, "200");
    fields.put(PAGE_MEANING, pageMeaning);
    fields.put(PUBLISHER, "Наука");
    fields.put(CITY, "М.");
    fields.put(EDITION, "2-е изд.");
    fields.put(ISBN, "9780140328721");
    fields.put(URL, "https://parser.example/book");
    fields.put(ACCESS_DATE, "01.10.2000");
    fields.put(DOI, "10.1234/item");
    fields.put(EDN, "ABCDEF");
    fields.put(DOCUMENT_TYPE, label);
    assertThat(fields).hasSize(17);
    var context = Map.of("url", "https://example.test/book", "accessDate", "2026-10-27",
        "hostingResource", "Библиотека", "republicationNote", "Копия издания",
        "paginationPreserved", true, "accessNote", "Доступ по подписке");
    var expectedContext = new Context(Profile.parse(profile), "https://example.test/book",
        LocalDate.of(2026, 10, 27), "Библиотека", "Копия издания", true, "Доступ по подписке");
    var expected = formatter.format(fields, expectedContext);
    assertThat(expected.status()).isEqualTo(expectedStatus);
    var expectedJson = (ObjectNode) json.valueToTree(expected);
    expectedJson.put("title", "Пример");
    expectedJson.put("source_type", sourceType);
    var response = mvc.perform(post("/api/format-profile/")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
        .andExpect(status().isOk())
        .andReturn().getResponse();
    assertThat(json.readTree(response.getContentAsByteArray())).isEqualTo(expectedJson);
  }

  @ParameterizedTest
  @CsvSource({"/api/format-profile, GOST705", "/api/format-profile/, GOST705",
      "/api/format-profile, GOST108", "/api/format-profile/, GOST108"})
  void returnsIndependentTitleTypeAndCitationForBothProfiles(String path, String profile) throws Exception {
    var fields = new EnumMap<ReferenceField, String>(ReferenceField.class);
    fields.put(TITLE, "  Название  статьи  ");
    fields.put(CONTAINER_TITLE, "Название журнала");
    fields.put(DOCUMENT_TYPE, "Журнальная статья");
    fields.put(YEAR, "2024");
    var context = Map.of("url", "https://example.test/article", "accessDate", "2026-10-27");
    var expectedContext = new Context(Profile.parse(profile), "https://example.test/article",
        LocalDate.of(2026, 10, 27));
    String expectedCitation = "Название статьи // Название журнала. — 2024."
        + (profile.equals("GOST108") ? " — URL: https://example.test/article (дата обращения: 27.10.2026)." : "");
    var expected = (ObjectNode) json.valueToTree(formatter.format(fields, expectedContext));
    expected.put("title", "  Название  статьи  ");
    expected.put("source_type", "journal-article");
    var result = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("  Название  статьи  "))
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.formatted").value(expectedCitation))
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andReturn().getResponse();
    assertThat(json.readTree(result.getContentAsByteArray())).isEqualTo(expected);

    for (String documentType : List.of("Раздел книги", "Неизвестный источник")) {
      fields.put(DOCUMENT_TYPE, documentType);
      fields.put(TITLE, "Глава книги");
      fields.put(CONTAINER_TITLE, "Сборник");
      String sourceType = documentType.equals("Раздел книги") ? "book-chapter" : null;
      var draft = formatter.format(fields, expectedContext);
      var expectedDraft = (ObjectNode) json.valueToTree(draft);
      expectedDraft.put("title", "Глава книги");
      expectedDraft.put("source_type", sourceType);
      var review = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
              .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.title").value("Глава книги"))
          .andExpect(jsonPath("$.source_type").hasJsonPath())
          .andExpect(jsonPath("$.source_type").value(org.hamcrest.Matchers.is(sourceType)))
          .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
          .andExpect(jsonPath("$.issues.DOCUMENT_TYPE").exists())
          .andExpect(jsonPath("$.formatted").value(draft.formatted()))
          .andReturn().getResponse();
      assertThat(json.readTree(review.getContentAsByteArray())).isEqualTo(expectedDraft);
    }
  }

  @ParameterizedTest
  @CsvSource({"/api/format-profile, GOST705", "/api/format-profile/, GOST705",
      "/api/format-profile, GOST108", "/api/format-profile/, GOST108"})
  void incompleteProfilesReturnExplicitNullTitleWithoutSubstitutingContainerOrHostingResource(
      String path, String profile) throws Exception {
    var fields = json.createObjectNode().put("DOCUMENT_TYPE", "Журнальная статья")
        .put("CONTAINER_TITLE", "Название журнала").put("YEAR", "2024");
    var context = Map.of("hostingResource", "Сайт библиотеки");
    for (var inputTitle : List.of(json.getNodeFactory().missingNode(), json.getNodeFactory().nullNode(),
        json.getNodeFactory().textNode(""), json.getNodeFactory().textNode("\u00a0\u202f"))) {
      if (inputTitle.isMissingNode()) fields.remove("TITLE");
      else fields.set("TITLE", inputTitle);
      var expectedFields = new EnumMap<ReferenceField, String>(ReferenceField.class);
      fields.fields().forEachRemaining(field -> {
        if (field.getValue().isTextual()) expectedFields.put(ReferenceField.valueOf(field.getKey()),
            field.getValue().asText());
      });
      var expectedContext = new Context(Profile.parse(profile), "", null, "Сайт библиотеки", "", null, "");
      var expected = formatter.format(expectedFields, expectedContext);
      var expectedJson = (ObjectNode) json.valueToTree(expected);
      expectedJson.putNull("title");
      expectedJson.put("source_type", "journal-article");
      var review = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
              .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.title").hasJsonPath())
          .andExpect(jsonPath("$.title").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.source_type").value("journal-article"))
          .andExpect(jsonPath("$.formatted").value(expected.formatted()))
          .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
          .andExpect(jsonPath("$.issues.TITLE").exists())
          .andReturn().getResponse();
      assertThat(json.readTree(review.getContentAsByteArray())).isEqualTo(expectedJson);
    }
    fields.put("TITLE", 42);
    mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
        .andExpect(status().isBadRequest())
        .andExpect(content().json("""
            {"detail":"Реквизиты должны быть строками или null"}
            """, org.springframework.test.json.JsonCompareMode.STRICT));
  }

  @Test
  void missingContextDoesNotUseParserUrlOrReturnNormativeSuccess() throws Exception {
    var body =
        Map.of(
            "profile",
            "gost-7-0-108-2022",
            "fields",
            Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример", "URL", "https://parser.example"),
            "context",
            Map.of());
    mvc.perform(
            post("/api/format-profile/")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
        .andExpect(jsonPath("$['issues']['context.url']").exists())
        .andExpect(jsonPath("$['issues']['context.accessDate']").exists());
  }

  @Test
  void rejectsUnknownProfilesGoldContextAndInvalidFieldTypes() throws Exception {
    for (Object body :
        List.of(
            Map.of("profile", "APA", "fields", Map.of(), "context", Map.of()),
            Map.of("profile", "GOST108", "fields", Map.of("YEAR", 2026), "context", Map.of()),
            Map.of(
                "profile",
                "GOST108",
                "fields",
                Map.of(),
                "context",
                Map.of("expectedCitation", "Эталон")),
            Map.of(
                "profile", "GOST108", "fields", Map.of("hidden", "значение"), "context", Map.of()),
            Map.of(
                "profile",
                "GOST108",
                "fields",
                Map.of(),
                "context",
                Map.of("accessDate", "31.02.2026")),
            Map.of(
                "profile",
                "GOST108",
                "fields",
                Map.of(),
                "context",
                Map.of("paginationPreserved", "yes"))))
      mvc.perform(
              post("/api/format-profile/")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json.writeValueAsBytes(body)))
          .andExpect(status().isBadRequest());
  }

  @ParameterizedTest
  @ValueSource(ints = {4000, 4001})
  void retainsHttpContextLengthBoundaryAfterNormalization(int length) throws Exception {
    String note = "x".repeat(length);
    var body = Map.of("profile", "gost-7-0-108-2022",
        "fields", Map.of("DOCUMENT_TYPE", "Сайт", "TITLE", "Пример"),
        "context", Map.of("url", "https://example.test", "accessDate", "2026-10-27",
            "accessNote", "  " + note + "  "));
    var response = mvc.perform(post("/api/format-profile/")
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    if (length == 4000) {
      response.andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("FORMATTED"))
          .andExpect(jsonPath("$.context.accessNote").value(note))
          .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.endsWith(
              "Режим доступа: " + note + ".")));
    } else {
      response.andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.detail").value("Слишком длинное значение контекста"));
      assertThat(json.readTree(response.andReturn().getResponse().getContentAsByteArray()))
          .isEqualTo(json.valueToTree(Map.of("detail", "Слишком длинное значение контекста")));
    }
  }
}
