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
    expectedJson.put("source_type", sourceType);
    var response = mvc.perform(post("/api/format-profile/")
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("profile", profile, "fields", fields, "context", context))))
        .andExpect(status().isOk())
        .andReturn().getResponse();
    assertThat(json.readTree(response.getContentAsByteArray())).isEqualTo(expectedJson);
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
