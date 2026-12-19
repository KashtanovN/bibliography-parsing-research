package ru.ssau.bibliography;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ApiIntegrationTest {
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    TestDatabase.configure(registry);
  }

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired StandardService standards;
  @Autowired StandardRepository repository;
  @Autowired ApiRequestFilter filter;
  @MockitoBean MetadataClient client;

  @BeforeEach
  void resetState() {
    filter.clearLimits();
    standards.load(FormatterTest.SCHEMA.deepCopy(), false);
    reset(client);
  }

  org.springframework.test.web.servlet.ResultActions postJson(String path, Object body)
      throws Exception {
    return mvc.perform(
        post(path).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body)));
  }

  @Test
  void schemaAndHealth() throws Exception {
    mvc.perform(get("/api/schema/"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.types.length()").value(8));
    mvc.perform(get("/api/health/"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ok"));
  }

  @Test
  void publicFormatAndFieldErrors() throws Exception {
    postJson("/api/format/", Map.of("source_type", "book", "fields", FormatterTest.book()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(
            jsonPath("$.formatted")
                .value("Иванов И. И., Петров П. П. Пример книги. — Москва : Наука, 2024."));
    postJson("/api/format/", Map.of("source_type", "book", "fields", Map.of()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.title").exists());
  }

  private ObjectNode websiteFields() {
    return mapper.createObjectNode().put("title", "Пример").put("url", "https://example.test");
  }

  @ParameterizedTest
  @CsvSource({"2024-03-15,15.03.2024", "2026-10-27,27.10.2026",
      "2024-02-29,29.02.2024", "0001-01-01,01.01.0001"})
  void manualAccessDateIsFormattedFromTheExactInput(String input, String display) throws Exception {
    var fields = websiteFields().put("accessDate", input);
    for (String path : new String[] {"/api/format", "/api/format/"}) {
      postJson(path, Map.of("source_type", "internet-resource", "fields", fields))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.source_type").value("internet-resource"))
          .andExpect(jsonPath("$.formatted").value(
              "Пример [Электронный ресурс]. — URL: https://example.test (дата обращения: "
                  + display + ")."));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"0000-01-01", "-0001-01-01", "+10000-01-01", "+2024-01-01",
      "2024-2-29", "29.02.2024", "2023-02-29", "2024-02-30", "2024-13-01",
      "٢٠٢٤-٠٣-١٥", "２０２４-０３-１５", " 2024-03-15", "2024-03-15 ",
      " 2024-03-15 ", " ", "\t", "\u00a0", "\u2003", "9999-12-31"})
  void manualAccessDateRejectsInvalidOrFutureValues(String date) throws Exception {
    for (String path : new String[] {"/api/format", "/api/format/"}) {
      postJson(path, Map.of("source_type", "internet-resource", "fields",
              websiteFields().put("accessDate", date)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.accessDate").value(
              "Введите корректную дату (не позже сегодняшней для даты обращения)"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format", "/api/format/"})
  void manualAccessDateRequiredAndTypeErrorsRespectSchema(String path) throws Exception {
    var fields = websiteFields();
    var body = Map.of("source_type", "internet-resource", "fields", fields);
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value("Заполните обязательное поле"));
    fields.put("accessDate", "");
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value("Заполните обязательное поле"));
    for (JsonNode input : new JsonNode[] {mapper.nullNode(), mapper.getNodeFactory().booleanNode(true),
        mapper.createObjectNode(), mapper.createArrayNode()}) {
      fields.set("accessDate", input);
      postJson(path, body).andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.accessDate").value("Введите текстовое значение"));
    }
    fields.put("accessDate", 20240315);
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value(
            "Введите корректную дату (не позже сегодняшней для даты обращения)"));

    var schema = FormatterTest.SCHEMA.deepCopy();
    for (JsonNode field : schema.path("types").path("internet-resource").path("fields")) {
      if (field.path("name").asText().equals("accessDate")) ((ObjectNode) field).put("required", false);
    }
    standards.load(schema, false);
    fields.remove("accessDate");
    postJson(path, body).andExpect(status().isOk())
        .andExpect(jsonPath("$.formatted").value(
            "Пример [Электронный ресурс]. — URL: https://example.test"));
    fields.put("accessDate", "");
    postJson(path, body).andExpect(status().isOk())
        .andExpect(jsonPath("$.formatted").value(
            "Пример [Электронный ресурс]. — URL: https://example.test"));
    fields.put("accessDate", " ");
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value(
            "Введите корректную дату (не позже сегодняшней для даты обращения)"));
  }

  @ParameterizedTest
  @CsvSource({"/api/format, text", "/api/format/, text",
      "/api/format, date", "/api/format/, date",
      "/api/format, select", "/api/format/, select"})
  void configuredAccessDateKeepsDisplayFormatAfterFieldTypeValidation(String path, String type)
      throws Exception {
    var schema = (ObjectNode) FormatterTest.SCHEMA.deepCopy();
    String version = "custom-access-date-" + type;
    schema.put("version", version);
    for (JsonNode field : schema.path("types").path("internet-resource").path("fields")) {
      if (field.path("name").asText().equals("accessDate")) {
        var config = (ObjectNode) field;
        config.put("type", type);
        if (type.equals("select")) {
          config.putArray("options").add("2024-03-15").add("2024-10-27")
              .add("0000-01-01").add("9999-12-31");
        }
      }
    }
    standards.load(schema, false);
    var schemaResponse = mvc.perform(get("/api/schema/")).andExpect(status().isOk())
        .andReturn().getResponse();
    assertThat(mapper.readTree(schemaResponse.getContentAsByteArray())).isEqualTo(schema);

    var fields = websiteFields();
    var body = Map.of("source_type", "internet-resource", "fields", fields);
    fields.put("accessDate", "2024-03-15");
    postJson(path, body).andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(version))
        .andExpect(jsonPath("$.formatted").value(
            "Пример [Электронный ресурс]. — URL: https://example.test (дата обращения: 15.03.2024)."));
    fields.put("accessDate", "2024-10-27");
    postJson(path, body).andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(version))
        .andExpect(jsonPath("$.formatted").value(
            "Пример [Электронный ресурс]. — URL: https://example.test (дата обращения: 27.10.2024)."));
    for (String invalid : new String[] {"0000-01-01", "9999-12-31", "2024-02-30", " 2024-03-15 "}) {
      fields.put("accessDate", invalid);
      postJson(path, body).andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.accessDate").value(
              "Введите корректную дату (не позже сегодняшней для даты обращения)"));
    }
    if (type.equals("select")) {
      // A calendar-valid date outside the configured ISO options must still be rejected.
      fields.put("accessDate", "2024-03-16");
      postJson(path, body).andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.accessDate").value(
              "Введите корректную дату (не позже сегодняшней для даты обращения)"));
    }
    fields.remove("accessDate");
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value("Заполните обязательное поле"));
    fields.put("accessDate", "");
    postJson(path, body).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.accessDate").value("Заполните обязательное поле"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format", "/api/format/"})
  void accessDateDoesNotAlterOtherManualTemplateFields(String path) throws Exception {
    var book = FormatterTest.book();
    postJson(path, Map.of("source_type", "book", "fields", book))
        .andExpect(status().isOk());
    book.put("accessDate", "2024-03-15");
    postJson(path, Map.of("source_type", "book", "fields", book))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields").value("Неизвестные поля: accessDate"));

    var patent = mapper.createObjectNode().put("country", "РФ").put("patentNumber", "123")
        .put("title", "Устройство").put("authors", "Иванов И.И.").put("publishDate", " 2024-01-02 ");
    var patentBody = Map.of("source_type", "patent", "fields", patent);
    postJson(path, patentBody).andExpect(status().isOk())
        .andExpect(jsonPath("$.formatted").value(
            "Патент РФ 123. Устройство / Иванов И. И. ; опубл. 02.01.2024."));
    patent.put("publishDate", "2024-02-30");
    postJson(path, patentBody).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fields.publishDate").value(
            "Введите корректную дату (не позже сегодняшней для даты обращения)"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format", "/api/format/"})
  void manualResponseExposesWorkTitleTypeAndWholeCitation(String path) throws Exception {
    var fields = Map.of("authors", "Иванов И.И.", "title", "  Пример  статьи  ",
        "journal", "Вестник", "year", "2024", "volume", "12", "issue", "3", "pages", "S12–S18");
    var response = postJson(path, Map.of("source_type", "journal-article", "fields", fields))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(mapper.valueToTree(Map.of(
        "title", "  Пример  статьи  ", "source_type", "journal-article",
        "formatted", "Иванов И. И. Пример статьи // Вестник. — 2024. — Т. 12, № 3. — С. S12–S18.",
        "standard", "gost-7-0-5-2008", "version", "1.0.0")));

    var incomplete = FormatterTest.book();
    incomplete.remove("title");
    postJson(path, Map.of("source_type", "book", "fields", incomplete))
        .andExpect(status().isBadRequest())
        .andExpect(content().json("""
            {"fields":{"title":"Заполните обязательное поле"}}
            """, org.springframework.test.json.JsonCompareMode.STRICT));
    incomplete.putNull("title");
    postJson(path, Map.of("source_type", "book", "fields", incomplete))
        .andExpect(status().isBadRequest())
        .andExpect(content().json("""
            {"fields":{"title":"Введите текстовое значение"}}
            """, org.springframework.test.json.JsonCompareMode.STRICT));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/format", "/api/format/"})
  void manualTitleIsIndependentOfFormattingTemplateAndMayBeNull(String path) throws Exception {
    var schema = FormatterTest.SCHEMA.deepCopy();
    var config = schema.path("types").path("book");
    for (var field : config.path("fields")) {
      if (field.path("name").asText().equals("title")) ((ObjectNode) field).put("required", false);
    }
    ((ArrayNode) config.path("parts").get(0).path("fields")).remove(1);
    standards.load(schema, false);
    var fields = FormatterTest.book();
    String expected = "Иванов И. И., Петров П. П. — Москва : Наука, 2024.";
    postJson(path, Map.of("source_type", "book", "fields", fields))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Пример книги"))
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.formatted").value(expected));

    fields.remove("title");
    postJson(path, Map.of("source_type", "book", "fields", fields))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").hasJsonPath())
        .andExpect(jsonPath("$.title").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.formatted").value(expected));
    fields.put("title", "\u00a0\u202f");
    postJson(path, Map.of("source_type", "book", "fields", fields))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").hasJsonPath())
        .andExpect(jsonPath("$.title").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.formatted").value(expected));
  }

  @Test
  void sharedProfilesAreAvailableThroughApplicationApi() throws Exception {
    mvc.perform(get("/api/formatting-profiles/"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.profiles.length()").value(2));
    postJson(
            "/api/format-profile/",
            Map.of(
                "profile", "gost-7-0-108-2022",
                "fields",
                    Map.of(
                        "DOCUMENT_TYPE",
                        "Журнальная статья",
                        "TITLE",
                        "Пример статьи",
                        "AUTHORS",
                        "Иванов И. И.",
                        "CONTAINER_TITLE",
                        "Журнал",
                        "YEAR",
                        "2024"),
                "context",
                    Map.of("url", "https://example.test/article", "accessDate", "2026-10-27")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.profile").value("gost-7-0-108-2022"))
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andExpect(
            jsonPath("$.formatted")
                .value(
                    "Иванов, И. И. Пример статьи // Журнал. — 2024. — URL:"
                        + " https://example.test/article (дата обращения: 27.10.2026)."));
  }

  @Test
  void invalidPayloads() throws Exception {
    for (Object body :
        new Object[] {
          Map.of(),
          Map.of("fields", new Object[] {}, "source_type", "book"),
          Map.of("identifier", ""),
          new Object[] {},
          "text"
        }) postJson("/api/format/", body).andExpect(status().isBadRequest());
    postJson("/api/format/", Map.of("source_type", "wrong", "fields", Map.of()))
        .andExpect(status().isBadRequest());
    postJson("/api/import/", Map.of("identifier", "x".repeat(513)))
        .andExpect(status().isBadRequest());
    mvc.perform(post("/api/format/").contentType(MediaType.APPLICATION_JSON).content("{"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void rulesUpdateWithoutRestart() throws Exception {
    var schema = FormatterTest.SCHEMA.deepCopy();
    ((ObjectNode) schema.path("types").path("book").path("parts").get(0)).put("prefix", "Тест: ");
    standards.load(schema, false);
    postJson("/api/format/", Map.of("source_type", "book", "fields", FormatterTest.book()))
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.startsWith("Тест: ")));
  }

  @Test
  void configuredRuleVersionIsSharedByManualAndImportWithoutChangingShortProfile() throws Exception {
    var schema = (ObjectNode) FormatterTest.SCHEMA.deepCopy();
    schema.put("version", "2.0-test");
    ((ObjectNode) schema.path("types").path("book").path("parts").get(0)).put("prefix", "Тест: ");
    standards.load(schema, false);
    mvc.perform(get("/api/schema"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value("2.0-test"));
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"book","title":["Книга"],"author":[{"family":"Иванов","given":"Иван"}],
        "publisher":"Наука","publisher-location":"Самара","published":{"date-parts":[[2024]]}}}
        """));
    var imported = mapper.readTree(postJson("/api/import", Map.of("identifier", "10.1234/book"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.standard").value("gost-7-0-5-2008"))
        .andExpect(jsonPath("$.version").value("2.0-test"))
        .andExpect(jsonPath("$.formatted").value("Тест: Иванов И. Книга. — Самара : Наука, 2024."))
        .andExpect(jsonPath("$.errors").isEmpty())
        .andReturn().getResponse().getContentAsByteArray());
    var manuallyFormatted = mapper.readTree(postJson("/api/format", Map.of(
        "source_type", "book", "fields", imported.get("fields")))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsByteArray());
    assertThat(manuallyFormatted).isEqualTo(mapper.valueToTree(Map.of(
        "title", "Книга",
        "source_type", "book", "standard", "gost-7-0-5-2008", "version", "2.0-test",
        "formatted", "Тест: Иванов И. Книга. — Самара : Наука, 2024.")));
    postJson("/api/format-profile", Map.of("profile", "gost-7-0-5-2008",
        "fields", Map.of("DOCUMENT_TYPE", "Книга", "AUTHORS", "Иванов И.", "TITLE", "Книга",
            "CITY", "Самара", "PUBLISHER", "Наука", "YEAR", "2024"), "context", Map.of()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.formatterVersion").value("shared-short-v1"))
        .andExpect(jsonPath("$.profile").value("gost-7-0-5-2008"))
        .andExpect(jsonPath("$.status").value("FORMATTED"))
        .andExpect(jsonPath("$.formatted").value("Иванов, И. Книга. — Самара : Наука, 2024."));
  }

  @Test
  void missingConfiguredTemplateReturnsFieldErrorOrImportReview() throws Exception {
    var schema = FormatterTest.SCHEMA.deepCopy();
    ((ObjectNode) schema.path("types")).remove("book");
    standards.load(schema, false);
    postJson("/api/format/", Map.of("source_type", "book", "fields", FormatterTest.book()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.source_type").value("Выберите существующий тип источника"));
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"book","title":["Книга"]}}
        """));
    postJson("/api/import/", Map.of("identifier", "10.1234/book"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.template_type").value("book"))
        .andExpect(jsonPath("$.fields").isEmpty())
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").isEmpty())
        .andExpect(jsonPath("$.errors.source_type").value("Выберите существующий тип источника"))
        .andExpect(jsonPath("$.warnings.length()").value(2));
  }

  @Test
  void startupKeepsReviewedRules() {
    var schema = FormatterTest.SCHEMA.deepCopy();
    ((ObjectNode) schema).put("label", "Проверенный профиль");
    standards.load(schema, false);
    standards.load(FormatterTest.SCHEMA.deepCopy(), true);
    assertThat(standards.current().label).isEqualTo("Проверенный профиль");
  }

  @Test
  void invalidSchemaDoesNotOverwriteRules() {
    var schema = FormatterTest.SCHEMA.deepCopy();
    ((ObjectNode) schema).remove("types");
    assertThatThrownBy(() -> standards.load(schema, false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(standards.current().schema.path("types").size()).isEqualTo(8);
  }

  @Test
  void missingRulesHealth() throws Exception {
    repository.deleteAll();
    mvc.perform(get("/api/health/"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.status").value("not_ready"));
  }

  @Test
  void completeDoi() throws Exception {
    when(client.get(any()))
        .thenReturn(
            mapper.readTree(
                """
{"message":{"type":"journal-article","title":["A <i>test</i>"],"author":[{"family":"Ivanov","given":"Ivan Ivanovich"}],"container-title":["Journal"],"published":{"date-parts":[[2024]]},"volume":"5","issue":"2","page":"S1–S4"}}
"""));
    postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.formatted").value(org.hamcrest.Matchers.startsWith("Ivanov I. I. A test")))
        .andExpect(jsonPath("$.errors").isEmpty())
        .andExpect(jsonPath("$.provider").value("Crossref"));
    verify(client).get(URI.create("https://api.crossref.org/works/10.1234%2Ftest"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/import", "/api/import/"})
  void doiResponseExposesWorkTitleTypeAndCitationWithoutChangingLegacyFields(String path) throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","title":["A <i>test</i>"],
        "author":[{"family":"Ivanov","given":"Ivan Ivanovich"}],"container-title":["Journal"],
        "published":{"date-parts":[[2024]]},"volume":"5","issue":"2","page":"S1–S4"}}
        """));
    postJson(path, Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(content().json("""
            {"title":"A test","source_type":"journal-article","template_type":"journal-article",
            "fields":{"title":"A test","authors":"Ivanov I. I.","journal":"Journal",
            "year":"2024","volume":"5","issue":"2","pages":"S1–S4","doi":"10.1234/test"},
            "provider":"Crossref","source_url":"https://doi.org/10.1234/test","identifier":"10.1234/test",
            "standard":"gost-7-0-5-2008","version":"1.0.0",
            "formatted":"Ivanov I. I. A test // Journal. — 2024. — Т. 5, № 2. — С. S1–S4. — DOI 10.1234/test.",
            "errors":{},"warnings":["Проверьте импортированные сведения по первоисточнику."]}
            """, org.springframework.test.json.JsonCompareMode.STRICT));

    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"book-chapter","title":["Глава"],"container-title":["Сборник"],
        "author":[{"family":"Иванов","given":"Иван"}],"publisher":"Наука",
        "publisher-location":"Самара","issued":{"date-parts":[[2024]]},"page":"10-12"}}
        """));
    postJson(path, Map.of("identifier", "10.1234/chapter"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Глава"))
        .andExpect(jsonPath("$.source_type").value("book-chapter"))
        .andExpect(jsonPath("$.template_type").value("collection-article"))
        .andExpect(jsonPath("$.fields.collection").value("Сборник"))
        .andExpect(jsonPath("$.formatted").value(
            "Иванов И. Глава // Сборник. — Самара : Наука, 2024. — С. 10-12. — DOI 10.1234/chapter."))
        .andExpect(jsonPath("$.errors").isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/import", "/api/import/"})
  void importReviewKeepsTitleEvenWithoutFormatAndNeverUsesContainerAsTitle(String path) throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","title":["Title"],"container-title":["Journal"]}}
        """));
    postJson(path, Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Title"))
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.errors.volume").value("Заполните обязательное поле"))
        .andExpect(jsonPath("$.warnings.length()").value(2));
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","container-title":["Journal"]}}
        """));
    postJson(path, Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").hasJsonPath())
        .andExpect(jsonPath("$.title").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.fields.title").value(""))
        .andExpect(jsonPath("$.fields.journal").value("Journal"))
        .andExpect(jsonPath("$.errors.title").value("Заполните обязательное поле"));

    var schema = FormatterTest.SCHEMA.deepCopy();
    ((ObjectNode) schema.path("types")).remove("journal-article");
    standards.load(schema, false);
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","title":["Title"]}}
        """));
    postJson(path, Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Title"))
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.fields").isEmpty())
        .andExpect(jsonPath("$.errors.source_type").value("Выберите существующий тип источника"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/import", "/api/import/"})
  void isbnResponseExposesTitleForCompleteAndIncompleteProviderRecords(String path) throws Exception {
    var provider = (ObjectNode) mapper.readTree("""
        {"ISBN:9780140328721":{"title":"Fantastic Mr. Fox","authors":[{"name":"Roald Dahl"}],
        "publish_date":"October 1, 1988","publishers":[{"name":"Puffin"}],
        "publish_places":[{"name":"London"}],"number_of_pages":96}}
        """);
    when(client.get(any())).thenReturn(provider);
    postJson(path, Map.of("identifier", "9780140328721"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Fantastic Mr. Fox"))
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.formatted").value(
            "Roald Dahl Fantastic Mr. Fox. — London : Puffin, 1988. — 96 с. — ISBN 9780140328721."))
        .andExpect(jsonPath("$.provider").value("Open Library"))
        .andExpect(jsonPath("$.source_url").value("https://openlibrary.org/isbn/9780140328721"))
        .andExpect(jsonPath("$.identifier").value("9780140328721"))
        .andExpect(jsonPath("$.errors").isEmpty());
    var record = (ObjectNode) provider.get("ISBN:9780140328721");
    record.remove("publish_places");
    postJson(path, Map.of("identifier", "9780140328721"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Fantastic Mr. Fox"))
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.errors.city").value("Заполните обязательное поле"));
    record.putNull("title");
    postJson(path, Map.of("identifier", "9780140328721"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").hasJsonPath())
        .andExpect(jsonPath("$.title").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.source_type").value("book"))
        .andExpect(jsonPath("$.formatted").hasJsonPath())
        .andExpect(jsonPath("$.formatted").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.errors.title").value("Заполните обязательное поле"));
    when(client.get(any())).thenReturn(mapper.createObjectNode());
    postJson(path, Map.of("identifier", "9780140328721"))
        .andExpect(status().isNotFound())
        .andExpect(content().json("""
            {"detail":"Не удалось найти источник. Проверьте идентификатор."}
            """, org.springframework.test.json.JsonCompareMode.STRICT));
  }

  @ParameterizedTest
  @CsvSource({"'', e01234", "11-19, 11-19"})
  void importedArticleNumbersKeepHistoricalPresentationAndManualRoundTrip(String page,
      String presentedPages) throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","title":["Статья"],"author":[{"family":"Иванов","given":"Иван"}],
        "container-title":["Журнал"],"year":"2024","published":{"date-parts":[[2024]]},"volume":"5",
        "issue":"2","article-number":"e01234","page":"%s"}}
        """.formatted(page)));
    String expected = "Иванов И. Статья // Журнал. — 2024. — Т. 5, № 2. — С. "
        + presentedPages + ". — DOI 10.1234/article.";
    var imported = mapper.readTree(postJson("/api/import/", Map.of("identifier", "10.1234/article"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.template_type").value("journal-article"))
        .andExpect(jsonPath("$.fields.pages").value(presentedPages))
        .andExpect(jsonPath("$.fields.articleNumber").doesNotHaveJsonPath())
        .andExpect(jsonPath("$.standard").value("gost-7-0-5-2008"))
        .andExpect(jsonPath("$.version").value("1.0.0"))
        .andExpect(jsonPath("$.formatted").value(expected))
        .andExpect(jsonPath("$.errors").isEmpty())
        .andExpect(jsonPath("$.warnings.length()").value(1))
        .andReturn().getResponse().getContentAsByteArray());
    postJson("/api/format/", Map.of("source_type", "journal-article", "fields", imported.get("fields")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.formatted").value(expected));
  }

  @ParameterizedTest
  @CsvSource({"true, ''", "false, ''", "true, 11-19", "false, 11-19"})
  void explicitArticleNumberAndPagesRoundTripSeparatelyWithCustomSchema(boolean pagesRequired,
      String page) throws Exception {
    standards.load(CitationFormattingServiceTest.schemaWithArticleNumber(pagesRequired), false);
    var fields = mapper.createObjectNode().put("authors", "Иванов И.").put("title", "Статья")
        .put("journal", "Журнал").put("year", "2024").put("volume", "5").put("issue", "2")
        .put("doi", "10.1234/article").put("articleNumber", "e01234");
    if (!page.isEmpty()) fields.put("pages", page);
    boolean missingRequiredPages = pagesRequired && page.isEmpty();
    String expected = "Иванов И. Статья // Журнал. — 2024. — Т. 5, № 2."
        + (page.isEmpty() ? "" : " — С. " + page + ".") + " — DOI 10.1234/article. — Ст. e01234.";
    var manuallyFormatted = postJson("/api/format/", Map.of("source_type", "journal-article", "fields", fields));
    if (missingRequiredPages) {
      manuallyFormatted.andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.pages").value("Заполните обязательное поле"));
    } else {
      manuallyFormatted.andExpect(status().isOk())
          .andExpect(jsonPath("$.version").value("2.1-number-test"))
          .andExpect(jsonPath("$.formatted").value(expected));
    }

    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"journal-article","title":["Статья"],"author":[{"family":"Иванов","given":"Иван"}],
        "container-title":["Журнал"],"published":{"date-parts":[[2024]]},"volume":"5","issue":"2",
        "article-number":"e01234","page":"%s"}}
        """.formatted(page)));
    var response = postJson("/api/import/", Map.of("identifier", "10.1234/article"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value("journal-article"))
        .andExpect(jsonPath("$.template_type").value("journal-article"))
        .andExpect(jsonPath("$.version").value("2.1-number-test"))
        .andExpect(jsonPath("$.fields.articleNumber").value("e01234"));
    if (page.isEmpty()) response.andExpect(jsonPath("$.fields.pages").doesNotHaveJsonPath());
    else response.andExpect(jsonPath("$.fields.pages").value(page));
    if (missingRequiredPages) {
      response.andExpect(jsonPath("$.formatted").hasJsonPath())
          .andExpect(jsonPath("$.formatted").isEmpty())
          .andExpect(jsonPath("$.errors.pages").value("Заполните обязательное поле"))
          .andExpect(jsonPath("$.warnings.length()").value(2));
    } else {
      response.andExpect(jsonPath("$.formatted").value(expected))
          .andExpect(jsonPath("$.errors").isEmpty())
          .andExpect(jsonPath("$.warnings.length()").value(1));
    }
    var imported = mapper.readTree(response.andReturn().getResponse().getContentAsByteArray());
    var roundTrip = postJson("/api/format/", Map.of("source_type", "journal-article",
        "fields", imported.get("fields")));
    if (missingRequiredPages) {
      roundTrip.andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.fields.pages").value("Заполните обязательное поле"));
    } else {
      roundTrip.andExpect(status().isOk()).andExpect(jsonPath("$.formatted").value(expected));
    }
  }

  @ParameterizedTest
  @CsvSource({"book-chapter, book-chapter", "proceedings-article, collection-article"})
  void crossrefTypeRoundTripsThroughExistingCollectionTemplate(String providerType, String code)
      throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("""
        {"message":{"type":"%s","title":["Глава"],"container-title":["Сборник"],
        "author":[{"family":"Иванов","given":"Иван"}],"publisher":"Наука",
        "publisher-location":"Самара","issued":{"date-parts":[[2024]]},"page":"10-12"}}
        """.formatted(providerType)));
    var response = postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.source_type").value(code))
        .andExpect(jsonPath("$.template_type").value("collection-article"))
        .andExpect(jsonPath("$.fields.collection").value("Сборник"))
        .andExpect(jsonPath("$.formatted").isString())
        .andExpect(jsonPath("$.errors").isEmpty())
        .andReturn().getResponse();
    var imported = mapper.readTree(response.getContentAsByteArray());
    for (String inputType : java.util.Set.of("collection-article", "book-chapter")) {
      postJson("/api/format/", Map.of("source_type", inputType, "fields", imported.get("fields")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.source_type").value(inputType))
          .andExpect(jsonPath("$.formatted").value(imported.path("formatted").asText()));
    }
  }

  @Test
  void incompleteDoiDoesNotInvent() throws Exception {
    when(client.get(any()))
        .thenReturn(
            mapper.readTree("{\"message\":{\"type\":\"journal-article\",\"title\":[\"Title\"]}}"));
    postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.formatted").isEmpty())
        .andExpect(jsonPath("$.errors.volume").exists())
        .andExpect(jsonPath("$.fields.year").value(""));
  }

  @Test
  void partialIsbn() throws Exception {
    when(client.get(any()))
        .thenReturn(
            mapper.readTree(
                """
{"ISBN:9780140328721":{"title":"Fantastic Mr. Fox","authors":[{"name":"Roald Dahl"}],"publish_date":"October 1, 1988","publishers":[{"name":"Puffin"}],"number_of_pages":96}}
"""));
    postJson("/api/import/", Map.of("identifier", "9780140328721"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.errors.city").exists())
        .andExpect(jsonPath("$.fields.authors").value("Roald Dahl"))
        .andExpect(jsonPath("$.fields.year").value("1988"));
  }

  @Test
  void isbnNotFound() throws Exception {
    when(client.get(any())).thenReturn(mapper.createObjectNode());
    postJson("/api/import/", Map.of("identifier", "9780140328721"))
        .andExpect(status().isNotFound());
  }

  @Test
  void unsupportedPublication() throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("{\"message\":{\"type\":\"dataset\"}}"));
    postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isUnprocessableEntity());
  }

  @Test
  void malformedProvider() throws Exception {
    when(client.get(any())).thenReturn(mapper.readTree("{\"message\":[]}"));
    postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isBadGateway());
  }

  @Test
  void providerUnavailable() throws Exception {
    when(client.get(any())).thenThrow(new ApiProblem(503, "Источник данных недоступен."));
    postJson("/api/import/", Map.of("identifier", "10.1234/test"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").exists());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://127.0.0.1/secret",
        "file:///etc/passwd",
        "9780140328722",
        "10.1234/bad doi"
      })
  void invalidIdentifiersNeverFetch(String identifier) throws Exception {
    postJson("/api/import/", Map.of("identifier", identifier)).andExpect(status().isBadRequest());
    verifyNoInteractions(client);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"1234567", "ABCDEF", "EDN:ABCDEF", "https://elibrary.ru/item.asp?id=12345"})
  void elibraryExplicitlyUnavailable(String identifier) throws Exception {
    postJson("/api/import/", Map.of("identifier", identifier))
        .andExpect(status().isNotImplemented());
    verifyNoInteractions(client);
  }

  @Test
  void importRateLimit() throws Exception {
    for (int i = 0; i < 20; i++)
      postJson("/api/import/", Map.of("identifier", "bad")).andExpect(status().isBadRequest());
    postJson("/api/import/", Map.of("identifier", "bad"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string("Retry-After", "60"));
  }

  @Test
  void globalRateLimit() throws Exception {
    for (int i = 0; i < 120; i++) mvc.perform(get("/api/health/")).andExpect(status().isOk());
    mvc.perform(get("/api/health/")).andExpect(status().isTooManyRequests());
  }

  @Test
  void oversizedBodyAndMethods() throws Exception {
    mvc.perform(
            post("/api/format/").contentType(MediaType.APPLICATION_JSON).content("x".repeat(32769)))
        .andExpect(status().isPayloadTooLarge());
    mvc.perform(get("/api/format/")).andExpect(status().isMethodNotAllowed());
    mvc.perform(get("/api/missing/")).andExpect(status().isNotFound());
  }
}
