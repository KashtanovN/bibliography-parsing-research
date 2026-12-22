package ru.ssau.bibliography.research;

import static org.junit.jupiter.api.Assertions.*;
import static ru.ssau.bibliography.research.HybridTestSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ru.ssau.bibliography.research.ResearchDataset.ParserInput;
import ru.ssau.bibliography.research.ReferenceField;

class HybridMergePolicyTest {
  private static final RulesCitationParser RULES = new RulesCitationParser();

  private static HybridMergePolicy.Decision decision(
      HybridMergePolicy.Merge merge, ReferenceField field) {
    return merge.decisions().stream()
        .filter(item -> item.field() == field)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void rulesAndStandaloneOllamaKeepOriginalContracts() throws Exception {
    var rules = RULES.parse(new ParserInput("ignored-id", JOURNAL));
    assertEquals("Иванов И. И.", rules.fields().get(ReferenceField.AUTHORS));
    assertEquals("Методы анализа", rules.fields().get(ReferenceField.TITLE));
    assertEquals("Научный журнал", rules.fields().get(ReferenceField.CONTAINER_TITLE));
    assertEquals("9 (78)", rules.fields().get(ReferenceField.ISSUE));
    assertEquals("2", rules.fields().get(ReferenceField.VOLUME));
    assertEquals("10–20", rules.fields().get(ReferenceField.PAGES));
    assertNull(rules.rawResponse());

    var ollama =
        new OllamaCitationParser(
            URI.create(ENDPOINT), MODEL, Duration.ofSeconds(180));
    assertEquals("ollama", ollama.name());
    assertEquals("citation-extraction-v2", OllamaCitationParser.PROMPT_VERSION);
    var expectedSettings =
        Map.of(
            "temperature", 0,
            "seed", 42,
            "think", false,
            "numCtx", 8192,
            "numPredict", 2048);
    assertEquals(expectedSettings, ollama.configuration().get("settings"));
    assertEquals("ollama-json-v1", ollama.configuration().get("adapterVersion"));

    var hybrid = new HybridCitationParser(URI.create(ENDPOINT), MODEL, Duration.ofSeconds(180));
    assertNotEquals(OllamaCitationParser.PROMPT_VERSION, HybridCitationParser.PROMPT_VERSION);
    assertEquals(expectedSettings, hybrid.configuration().get("settings"));
    assertEquals(ollama.configuration().get("schema"), hybrid.configuration().get("schema"));

    ObjectNode request = ollama.request(JOURNAL);
    assertEquals(MODEL, request.path("model").asText());
    assertFalse(request.path("stream").asBoolean());
    assertFalse(request.path("think").asBoolean());
    assertEquals("object", request.path("format").path("type").asText());
    assertFalse(request.path("format").path("additionalProperties").asBoolean());
    assertEquals(
        ReferenceField.values().length, request.path("format").path("required").size());
    assertEquals(0, request.path("options").path("temperature").asInt());
    assertEquals(42, request.path("options").path("seed").asInt());
    assertEquals(8192, request.path("options").path("num_ctx").asInt());
    assertEquals(2048, request.path("options").path("num_predict").asInt());
    JsonNode user =
        new ObjectMapper()
            .readTree(request.path("messages").get(1).path("content").asText());
    assertEquals(1, user.size());
    assertEquals(JOURNAL, user.path("rawCitation").asText());
    String serialized = request.toString();
    assertFalse(serialized.contains("ruleFields"));
    assertFalse(serialized.contains("expectedFields"));
    assertFalse(serialized.contains("expectedCitation"));
    assertNotEquals(
        hybrid.configuration().get("systemPrompt"),
        ollama.configuration().get("systemPrompt"));
  }

  @Test
  void protectsIssueAndVolumeOnExampleWithErroneousModelResponse() {
    var ruleFields = RULES.parse(new ParserInput("fixture", JOURNAL)).fields();
    assertEquals("9 (78)", ruleFields.get(ReferenceField.ISSUE));
    assertEquals("2", ruleFields.get(ReferenceField.VOLUME));

    var merge =
        HybridMergePolicy.merge(
            JOURNAL,
            ruleFields,
            fieldMap(
                ReferenceField.ISSUE,
                "78",
                ReferenceField.VOLUME,
                "9",
                ReferenceField.PAGES,
                "9–78",
                ReferenceField.YEAR,
                "2019"));

    assertEquals("9 (78)", merge.fields().get(ReferenceField.ISSUE));
    assertEquals("2", merge.fields().get(ReferenceField.VOLUME));
    assertEquals("10–20", merge.fields().get(ReferenceField.PAGES));
    assertEquals("2021", merge.fields().get(ReferenceField.YEAR));
    assertEquals("RULE_KEPT_UNCONFIRMED_MODEL", decision(merge, ReferenceField.ISSUE).action());
    assertEquals("9 (78)", decision(merge, ReferenceField.ISSUE).finalValue());
    assertEquals("RULE_KEPT_UNCONFIRMED_MODEL", decision(merge, ReferenceField.VOLUME).action());
    assertEquals("2", decision(merge, ReferenceField.VOLUME).finalValue());
    assertTrue(merge.manualWarnings().stream().anyMatch(w -> w.contains("hybrid-manual: ISSUE")));
    assertTrue(merge.manualWarnings().stream().anyMatch(w -> w.contains("hybrid-manual: VOLUME")));
  }

  @Test
  void keepsPublicationYearFromOutputWhenTitleContainsAnotherYear() {
    String raw = "Иванов И.И. Результаты за 2020 г. // Журнал. 2024. Т. 2.";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.YEAR, "2024"),
            fieldMap(ReferenceField.YEAR, "2020"));
    assertEquals("2024", merge.fields().get(ReferenceField.YEAR));
    assertEquals(
        "RULE_KEPT_UNCONFIRMED_MODEL", decision(merge, ReferenceField.YEAR).action());
  }

  @Test
  void keepsConfirmedRuleYearWhenModelUsesYearFromTitle() {
    var merge =
        HybridMergePolicy.merge(
            "Иванов И.И. События 2020 г. — М.: Наука, 2024.",
            fieldMap(ReferenceField.YEAR, "2024"),
            fieldMap(ReferenceField.YEAR, "2020"));
    assertEquals("2024", merge.fields().get(ReferenceField.YEAR));
    assertEquals(
        "RULE_KEPT_UNCONFIRMED_MODEL", decision(merge, ReferenceField.YEAR).action());
  }

  @Test
  void requiresExplicitMarkersAndAcceptConfirmedFormalReplacement() {
    var bareNumbers =
        HybridMergePolicy.merge(
            "Иванов И.И. Заметка. 9 (78) 2. 2021.",
            fieldMap(ReferenceField.TITLE, "Заметка"),
            fieldMap(
                ReferenceField.ISSUE,
                "9",
                ReferenceField.VOLUME,
                "2",
                ReferenceField.PAGES,
                "9",
                ReferenceField.YEAR,
                "2021"));
    assertFalse(bareNumbers.fields().containsKey(ReferenceField.ISSUE));
    assertFalse(bareNumbers.fields().containsKey(ReferenceField.VOLUME));
    assertFalse(bareNumbers.fields().containsKey(ReferenceField.PAGES));
    assertFalse(bareNumbers.fields().containsKey(ReferenceField.YEAR));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED", decision(bareNumbers, ReferenceField.VOLUME).action());

    var confirmed =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(
                ReferenceField.VOLUME,
                "99",
                ReferenceField.ISSUE,
                "77",
                ReferenceField.PAGES,
                "1–2"),
            fieldMap(
                ReferenceField.VOLUME,
                "2",
                ReferenceField.ISSUE,
                "9 (78)",
                ReferenceField.PAGES,
                "10–20"));
    assertEquals("2", confirmed.fields().get(ReferenceField.VOLUME));
    assertEquals("9 (78)", confirmed.fields().get(ReferenceField.ISSUE));
    assertEquals("10–20", confirmed.fields().get(ReferenceField.PAGES));
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(confirmed, ReferenceField.VOLUME).action());
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(confirmed, ReferenceField.ISSUE).action());
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(confirmed, ReferenceField.PAGES).action());
  }

  @Test
  void acceptsConfirmedContainerTitleAndRejectsUnconfirmedAddition() {
    var ruleFields =
        fieldMap(
            ReferenceField.AUTHORS,
            "Иванов И. И.",
            ReferenceField.TITLE,
            "Методы анализа",
            ReferenceField.YEAR,
            "2021");

    var confirmed =
        HybridMergePolicy.merge(
            JOURNAL,
            ruleFields,
            fieldMap(ReferenceField.CONTAINER_TITLE, "Научный журнал"));
    assertEquals("Научный журнал", confirmed.fields().get(ReferenceField.CONTAINER_TITLE));
    assertEquals(
        "MODEL_ADDED_CONFIRMED", decision(confirmed, ReferenceField.CONTAINER_TITLE).action());

    var rejected =
        HybridMergePolicy.merge(
            JOURNAL,
            ruleFields,
            fieldMap(ReferenceField.CONTAINER_TITLE, "Другой журнал"));
    assertFalse(rejected.fields().containsKey(ReferenceField.CONTAINER_TITLE));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED", decision(rejected, ReferenceField.CONTAINER_TITLE).action());
    assertTrue(
        rejected.manualWarnings().stream().anyMatch(w -> w.contains("CONTAINER_TITLE")));
  }

  @Test
  void handlesEmptyModelResponseAndRuleModelConflict() {
    var ruleFields =
        fieldMap(ReferenceField.TITLE, "Методы анализа", ReferenceField.YEAR, "2021");
    var empty = HybridMergePolicy.merge(JOURNAL, ruleFields, Map.of());
    assertEquals(ruleFields, empty.fields());
    assertEquals("RULE_KEPT_MODEL_EMPTY", decision(empty, ReferenceField.TITLE).action());
    assertEquals("EMPTY", decision(empty, ReferenceField.AUTHORS).action());

    var confirmedConflict =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.TITLE, "Другое название"),
            fieldMap(ReferenceField.TITLE, "Методы анализа"));
    assertEquals("Методы анализа", confirmedConflict.fields().get(ReferenceField.TITLE));
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(confirmedConflict, ReferenceField.TITLE).action());

    var unconfirmedConflict =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.TITLE, "Методы анализа"),
            fieldMap(ReferenceField.TITLE, "Другое название"));
    assertEquals("Методы анализа", unconfirmedConflict.fields().get(ReferenceField.TITLE));
    assertEquals(
        "RULE_KEPT_MODEL_UNCONFIRMED",
        decision(unconfirmedConflict, ReferenceField.TITLE).action());
    assertTrue(
        unconfirmedConflict.manualWarnings().stream().anyMatch(w -> w.contains("TITLE")));
  }

  @Test
  void prefersConfirmedQwenTitleRefinementOverTruncatedConfirmedRuleTitle() {
    var merge =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.TITLE, "Методы"),
            fieldMap(ReferenceField.TITLE, "Методы анализа"));
    assertEquals("Методы анализа", merge.fields().get(ReferenceField.TITLE));
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(merge, ReferenceField.TITLE).action());
  }

  @Test
  void rejectsCompilerProposedAsAuthor() {
    String raw = "Методы анализа / составитель Петров П.П. — М.: Наука, 2020.";
    var ruleFields =
        fieldMap(
            ReferenceField.TITLE,
            "Методы анализа",
            ReferenceField.CITY,
            "М.",
            ReferenceField.PUBLISHER,
            "Наука",
            ReferenceField.YEAR,
            "2020",
            ReferenceField.DOCUMENT_TYPE,
            "Книга");
    var merge =
        HybridMergePolicy.merge(raw, ruleFields, fieldMap(ReferenceField.AUTHORS, "Петров П. П."));
    assertFalse(merge.fields().containsKey(ReferenceField.AUTHORS));
    assertEquals("MODEL_ADDED_UNCONFIRMED", decision(merge, ReferenceField.AUTHORS).action());

    String edited = "Методы анализа / под редакцией Петров П.П. — М.: Наука, 2020.";
    var editedMerge =
        HybridMergePolicy.merge(
            edited, ruleFields, fieldMap(ReferenceField.AUTHORS, "Петров П. П."));
    assertFalse(editedMerge.fields().containsKey(ReferenceField.AUTHORS));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED", decision(editedMerge, ReferenceField.AUTHORS).action());
  }

  @Test
  void rejectsCompilerRoleMarkedAfterNameAtStartOfCitation() {
    String raw = "Петров П.П. (составитель). Сборник задач. — М.: Наука, 2020.";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.TITLE, "Сборник задач"),
            fieldMap(ReferenceField.AUTHORS, "Петров П. П."));
    assertFalse(merge.fields().containsKey(ReferenceField.AUTHORS));
  }

  @Test
  void rejectsUnconfirmedAdditionalAuthorWhenRuleAuthorsAreMissing() {
    var merge =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.TITLE, "Методы анализа"),
            fieldMap(ReferenceField.AUTHORS, "Иванов И. И. | Петров П. П."));
    assertFalse(merge.fields().containsKey(ReferenceField.AUTHORS));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED", decision(merge, ReferenceField.AUTHORS).action());
  }

  @Test
  void rejectsTitleProposedAsAuthorWhenRuleAuthorsMissing() {
    var merge =
        HybridMergePolicy.merge(
            "Методы анализа. — М.: Наука, 2020.",
            fieldMap(ReferenceField.TITLE, "Методы анализа"),
            fieldMap(ReferenceField.AUTHORS, "Методы анализа"));
    assertFalse(merge.fields().containsKey(ReferenceField.AUTHORS));
    assertEquals("MODEL_ADDED_UNCONFIRMED", decision(merge, ReferenceField.AUTHORS).action());
    assertTrue(
        merge.manualWarnings().stream().anyMatch(w -> w.contains("AUTHORS")));
  }

  @Test
  void rejectsForeignRoleValueMovedFromContainerIntoTitle() {
    var ruleFields =
        fieldMap(
            ReferenceField.TITLE,
            "Методы анализа",
            ReferenceField.CONTAINER_TITLE,
            "Научный журнал");
    var merge =
        HybridMergePolicy.merge(
            JOURNAL,
            ruleFields,
            fieldMap(
                ReferenceField.TITLE,
                "Научный журнал",
                ReferenceField.PUBLISHER,
                "Научный журнал"));
    assertEquals("Методы анализа", merge.fields().get(ReferenceField.TITLE));
    assertFalse(merge.fields().containsKey(ReferenceField.PUBLISHER));
    assertEquals(
        "RULE_KEPT_MODEL_UNCONFIRMED", decision(merge, ReferenceField.TITLE).action());

    var movedIntoEmptyTitle =
        HybridMergePolicy.merge(
            JOURNAL, Map.of(), fieldMap(ReferenceField.TITLE, "Научный журнал"));
    assertFalse(movedIntoEmptyTitle.fields().containsKey(ReferenceField.TITLE));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED",
        decision(movedIntoEmptyTitle, ReferenceField.TITLE).action());
  }

  @Test
  void validatesDocumentTypeAgainstSchemaAndContext() {
    var rules =
        fieldMap(
            ReferenceField.DOCUMENT_TYPE,
            "Журнальная статья",
            ReferenceField.TITLE,
            "Методы анализа");
    var invalid =
        HybridMergePolicy.merge(
            JOURNAL, rules, fieldMap(ReferenceField.DOCUMENT_TYPE, "Обзор"));
    assertEquals("Журнальная статья", invalid.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "RULE_KEPT_MODEL_UNCONFIRMED", decision(invalid, ReferenceField.DOCUMENT_TYPE).action());

    var unsupported =
        HybridMergePolicy.merge(
            JOURNAL, rules, fieldMap(ReferenceField.DOCUMENT_TYPE, "Книга"));
    assertEquals("Журнальная статья", unsupported.fields().get(ReferenceField.DOCUMENT_TYPE));

    var nonSchemaLabel =
        HybridMergePolicy.merge(
            "Федеральный закон «О связи» // Собрание законодательства РФ. 2003. № 20. Ст. 100.",
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный акт"),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный документ"));
    assertEquals("Нормативный акт", nonSchemaLabel.fields().get(ReferenceField.DOCUMENT_TYPE));

    var nonSchemaModelOnly =
        HybridMergePolicy.merge(
            "Федеральный закон «О связи» // Собрание законодательства РФ. 2003. № 20. Ст. 100.",
            Map.of(),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный"));
    assertFalse(nonSchemaModelOnly.fields().containsKey(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED",
        decision(nonSchemaModelOnly, ReferenceField.DOCUMENT_TYPE).action());

    var supportedModelOnly =
        HybridMergePolicy.merge(
            "Федеральный закон «О связи» // Собрание законодательства РФ. 2003. № 20. Ст. 100.",
            Map.of(),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный документ"));
    assertEquals(
        "Нормативный документ", supportedModelOnly.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "MODEL_ADDED_CONFIRMED",
        decision(supportedModelOnly, ReferenceField.DOCUMENT_TYPE).action());
  }

  @Test
  void replacesWrongRuleDocumentTypeWithConfirmedModelCategory() {
    String law =
        "Федеральный закон «О связи» // Собрание законодательства РФ. 2003. № 20. Ст. 100.";
    var ruleFields = RULES.parse(new ParserInput("fixture", law)).fields();
    assertEquals("Нормативный документ", ruleFields.get(ReferenceField.DOCUMENT_TYPE));

    var supportedRuleKept =
        HybridMergePolicy.merge(
            law, ruleFields, fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный акт"));
    assertEquals(
        "Нормативный документ", supportedRuleKept.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "RULE_KEPT_MODEL_UNCONFIRMED",
        decision(supportedRuleKept, ReferenceField.DOCUMENT_TYPE).action());

    var replaced =
        HybridMergePolicy.merge(
            law,
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Журнальная статья"),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Нормативный акт"));
    assertEquals("Нормативный акт", replaced.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "MODEL_REPLACED_CONFIRMED", decision(replaced, ReferenceField.DOCUMENT_TYPE).action());

    var journalReplaced =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Книга"),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Журнальная статья"));
    assertEquals(
        "Журнальная статья", journalReplaced.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "MODEL_REPLACED_CONFIRMED",
        decision(journalReplaced, ReferenceField.DOCUMENT_TYPE).action());
  }

  @Test
  void doesNotReplaceCollectionTypeWithJournalTypeOnlyBecauseOfSlashDelimiter() {
    String raw = "Иванов И.И. Доклад // Материалы конференции. 2021. С. 10–20.";
    var ruleFields = RULES.parse(new ParserInput("fixture", raw)).fields();
    assertEquals("Материал сборника", ruleFields.get(ReferenceField.DOCUMENT_TYPE));

    var merge =
        HybridMergePolicy.merge(
            raw,
            ruleFields,
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Журнальная статья"));
    assertEquals("Материал сборника", merge.fields().get(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "RULE_KEPT_MODEL_UNCONFIRMED", decision(merge, ReferenceField.DOCUMENT_TYPE).action());
  }

  @Test
  void rejectsJournalCategoryForCollectionWhenRuleCategoryMissing() {
    String raw = "Иванов И.И. Доклад // Материалы конференции. 2021. С. 10–20.";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.TITLE, "Доклад"),
            fieldMap(ReferenceField.DOCUMENT_TYPE, "Журнальная статья"));
    assertFalse(merge.fields().containsKey(ReferenceField.DOCUMENT_TYPE));
    assertEquals(
        "MODEL_ADDED_UNCONFIRMED", decision(merge, ReferenceField.DOCUMENT_TYPE).action());
  }

  @Test
  void validatesPagesAndDerivesPageMeaningConsistently() {
    var bookRules =
        fieldMap(
            ReferenceField.PAGES,
            "320",
            ReferenceField.PAGE_MEANING,
            "Общий объём",
            ReferenceField.DOCUMENT_TYPE,
            "Книга");
    var book =
        HybridMergePolicy.merge(
            BOOK,
            bookRules,
            fieldMap(
                ReferenceField.PAGES,
                "999",
                ReferenceField.PAGE_MEANING,
                "Указатель страниц",
                ReferenceField.DOCUMENT_TYPE,
                "Книга"));
    assertEquals("320", book.fields().get(ReferenceField.PAGES));
    assertEquals("Общий объём", book.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("RULE_KEPT_UNCONFIRMED_MODEL", decision(book, ReferenceField.PAGES).action());
    assertEquals("PAGE_MEANING_DERIVED", decision(book, ReferenceField.PAGE_MEANING).action());
    assertTrue(decision(book, ReferenceField.PAGE_MEANING).note().contains("RULES"));

    var derivedOnly =
        HybridMergePolicy.merge(
            BOOK, fieldMap(ReferenceField.PAGES, "320"), fieldMap(ReferenceField.PAGES, "320"));
    assertEquals("Общий объём", derivedOnly.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("PAGE_MEANING_DERIVED", decision(derivedOnly, ReferenceField.PAGE_MEANING).action());
    assertTrue(decision(derivedOnly, ReferenceField.PAGE_MEANING).note().contains("RAW"));

    var withoutPages =
        HybridMergePolicy.merge(
            "Иванов И.И. Заметка // Журнал. 2021.",
            fieldMap(ReferenceField.TITLE, "Заметка"),
            fieldMap(ReferenceField.PAGE_MEANING, "Указатель страниц"));
    assertFalse(withoutPages.fields().containsKey(ReferenceField.PAGE_MEANING));
    assertEquals(
        "PAGE_MEANING_DROPPED_NO_PAGES",
        decision(withoutPages, ReferenceField.PAGE_MEANING).action());

    var journal =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.PAGES, "10–20", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Указатель страниц", journal.fields().get(ReferenceField.PAGE_MEANING));

    var added =
        HybridMergePolicy.merge(
            JOURNAL,
            fieldMap(ReferenceField.TITLE, "Методы анализа"),
            fieldMap(ReferenceField.PAGES, "10–20"));
    assertEquals("10–20", added.fields().get(ReferenceField.PAGES));
    assertEquals("MODEL_ADDED_CONFIRMED", decision(added, ReferenceField.PAGES).action());
    assertEquals("Указатель страниц", added.fields().get(ReferenceField.PAGE_MEANING));
  }

  @Test
  void keepsExtentBeforeUrlWhenSchemeLooksLikeSeparator() {
    String raw =
        "Воронов А.А. Введение в динамику сложных управляемых систем. Москва: Наука,"
            + " 1985. 352 с. URL: https://reallib.org/reader?file=1212928&pg=3";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.PAGES, "352", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "352", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("352", merge.fields().get(ReferenceField.PAGES));
    assertEquals("Общий объём", merge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("PAGE_MEANING_DERIVED", decision(merge, ReferenceField.PAGE_MEANING).action());
  }

  @Test
  void keepsExtentBeforeDoiUrl() {
    String raw = "Семенова А.А. Вселенная новых видов искусства. М.: Ай Пи Ар Медиа, 2022. 132 с. https://doi.org/10.23682/120283";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.PAGES, "132", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "132", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Общий объём", merge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("132", merge.fields().get(ReferenceField.PAGES));
  }

  @Test
  void ignoresErroneousSpaceAfterSchemeBeforeSlashes() {
    String raw = "Михлин С.Г. Численная реализация вариационных методов. Москва : Наука, 1966. 432 с. URL: https : //publ.lib.ru/ARCHIVES/MIHLIN";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.PAGES, "432", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "432", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Общий объём", merge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("432", merge.fields().get(ReferenceField.PAGES));
  }

  @Test
  void realDelimiterStillWorksWithAndWithoutSpacesWhenUrlFollows() {
    String spaced = "Иванов И.И. Доклад // Журнал. 2021. С. 10–20. URL: https://example.org/a";
    var spacedMerge =
        HybridMergePolicy.merge(
            spaced,
            fieldMap(ReferenceField.PAGES, "10–20", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "10–20", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Указатель страниц", spacedMerge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("10–20", spacedMerge.fields().get(ReferenceField.PAGES));

    String unspaced = "Иванов И.И. Доклад//Журнал. 2021. С. 10–20. URL: https://example.org/a";
    var unspacedMerge =
        HybridMergePolicy.merge(
            unspaced,
            fieldMap(ReferenceField.PAGES, "10–20", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "10–20", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Указатель страниц", unspacedMerge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("10–20", unspacedMerge.fields().get(ReferenceField.PAGES));
  }

  @Test
  void urlWithPathDoubleSlashDoesNotBecomeBibliographicSeparator() {
    String raw = "Петров П.П. Основы анализа. М.: Наука, 2019. 320 с. URL: https://example.org/a//b";
    var merge =
        HybridMergePolicy.merge(
            raw,
            fieldMap(ReferenceField.PAGES, "320", ReferenceField.PAGE_MEANING, "Общий объём"),
            fieldMap(ReferenceField.PAGES, "320", ReferenceField.PAGE_MEANING, "Общий объём"));
    assertEquals("Общий объём", merge.fields().get(ReferenceField.PAGE_MEANING));
    assertEquals("320", merge.fields().get(ReferenceField.PAGES));
  }
}
