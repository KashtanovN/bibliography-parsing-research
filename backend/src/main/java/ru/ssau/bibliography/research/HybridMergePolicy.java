package ru.ssau.bibliography.research;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic rules -> Qwen -> rules merge.
 *
 * <p>The merge sees only the raw citation and two predictions. It never sees dataset metadata,
 * expected fields, formatting context, or the split. The policy is intentionally conservative.
 * Version {@code hybrid-merge-v1} is preserved in history; the current policy is
 * {@code hybrid-merge-v2}.
 */
final class HybridMergePolicy {
  static final String VERSION = "hybrid-merge-v2";

  static final Set<ReferenceField> FORMAL_FIELDS =
      EnumSet.of(
          ReferenceField.VOLUME,
          ReferenceField.ISSUE,
          ReferenceField.PAGES,
          ReferenceField.URL,
          ReferenceField.DOI,
          ReferenceField.ISBN,
          ReferenceField.EDN,
          ReferenceField.ACCESS_DATE,
          ReferenceField.YEAR);

  static final Set<String> DOCUMENT_TYPES =
      Set.of(
          "Книга",
          "Журнальная статья",
          "Материал сборника",
          "Раздел книги",
          "Газетная публикация",
          "Диссертация",
          "Автореферат диссертации",
          "Сайт",
          "Сетевой документ",
          "Нормативный акт",
          "Нормативный документ",
          "Стандарт");

  private static final Set<String> PAGE_MEANINGS =
      Set.of("Указатель страниц", "Общий объём");

  private static final Pattern VOLUME_MARKER =
      Pattern.compile("(?iu)(?:\\b[ТT]\\.|\\bтом\\b|\\bvol\\.)\\s*([0-9]+(?:[A-Za-zА-Яа-я])?)");
  private static final Pattern ISSUE_MARKER =
      Pattern.compile(
          "(?iu)(?:№|\\bвып\\.|\\bno\\.)\\s*([0-9]+(?:\\s*\\([0-9]+\\))?(?:[-–][0-9]+)?)");
  private static final Pattern PAGES_MARKER =
      Pattern.compile(
          "(?iu)(?:\\b[СC]\\.|\\bpp?\\.)\\s*([\\p{L}]?\\d+[\\p{L}]?(?:\\s*[-–—]\\s*[\\p{L}]?\\d+[\\p{L}]?)?)");
  private static final Pattern EXTENT_MARKER =
      Pattern.compile("(?iu)(\\d+)\\s*(?:с|стр|p)\\.(?:\\s|$)");
  private static final Pattern URL_MARKER =
      Pattern.compile("https?://[^\\s<>]+", Pattern.CASE_INSENSITIVE);
  private static final Pattern SCHEME_MARKER =
      Pattern.compile("(?iu)https?\\s*:\\s*//");
  private static final Pattern DOI_MARKER =
      Pattern.compile("10\\.\\d{4,9}/[^\\s<>]+", Pattern.CASE_INSENSITIVE);
  private static final Pattern ISBN_MARKER =
      Pattern.compile("(?i)\\bISBN(?:-1[03])?\\s*:?\\s*([0-9Xx][0-9Xx -]{8,22}[0-9Xx])");
  private static final Pattern EDN_MARKER = Pattern.compile("(?i)\\bEDN\\s*:\\s*([A-Z]{6})\\b");
  private static final Pattern ACCESS_DATE_MARKER =
      Pattern.compile("(?iu)дата\\s+обращения\\s*:\\s*(\\d{2}\\.\\d{2}\\.\\d{4})");
  private static final Pattern YEAR_MARKER =
      Pattern.compile(
          "(?iu)(?:(?:\\bгод(?:а|у)?\\b|\\bг\\.)\\s*(\\d{4})(?![\\d])"
              + "|(?<![\\d])(\\d{4})\\s*(?:г\\.|год(?:а|у)?)(?![\\p{L}\\d]))");

  private HybridMergePolicy() {}

  static Merge merge(
      String raw, Map<ReferenceField, String> rules, Map<ReferenceField, String> model) {
    String source = raw == null ? "" : raw.replaceAll("\\s+", " ").strip();
    Map<ReferenceField, String> finalFields = new LinkedHashMap<>();
    List<Decision> decisions = new ArrayList<>();
    List<String> manualWarnings = new ArrayList<>();

    for (ReferenceField field : ReferenceField.values()) {
      if (field == ReferenceField.PAGE_MEANING) continue;
      String rule = trim(rules.get(field));
      String llm = trim(model.get(field));
      if (FORMAL_FIELDS.contains(field)) mergeFormal(source, field, rule, llm, finalFields, decisions, manualWarnings);
      else mergeSemantic(source, field, rule, llm, finalFields, decisions, manualWarnings);
    }

    mergePageMeaning(source, rules, model, finalFields, decisions, manualWarnings);
    return new Merge(
        Map.copyOf(finalFields), List.copyOf(decisions), List.copyOf(manualWarnings));
  }

  private static void mergeFormal(
      String source,
      ReferenceField field,
      String rule,
      String llm,
      Map<ReferenceField, String> finalFields,
      List<Decision> decisions,
      List<String> manualWarnings) {
    if (blank(rule)) {
      if (blank(llm)) {
        decisions.add(decision(field, "EMPTY", rule, llm, ""));
        return;
      }
      if (!formalAmbiguous(source, field) && formalConfirmed(source, field, llm)) {
        finalFields.put(field, llm);
        decisions.add(decision(field, "MODEL_ADDED_CONFIRMED", rule, llm, llm));
      } else {
        decisions.add(decision(field, "MODEL_ADDED_UNCONFIRMED", rule, llm, ""));
        manualWarnings.add(
            "hybrid-manual: "
                + field.name()
                + " не принят из модели: нет явного маркера и полного значения в исходной строке");
      }
      return;
    }

    if (blank(llm) || same(field, rule, llm)) {
      finalFields.put(field, rule);
      decisions.add(
          decision(field, blank(llm) ? "RULE_KEPT_MODEL_EMPTY" : "AGREED", rule, llm, rule));
      return;
    }

    if (formalConfirmed(source, field, rule)) {
      finalFields.put(field, rule);
      decisions.add(
          decision(
              field,
              "RULE_KEPT_UNCONFIRMED_MODEL",
              rule,
              llm,
              rule,
              "правило подтверждено в контексте выходных данных"));
      manualWarnings.add(
          "hybrid-manual: "
              + field.name()
              + " остался от правил; модель предлагает иное значение при подтверждённом правиле");
      return;
    }

    if (field == ReferenceField.YEAR) {
      finalFields.put(field, rule);
      decisions.add(
          decision(
              field,
              "RULE_KEPT_UNCONFIRMED_MODEL",
              rule,
              llm,
              rule,
              "YEAR: непустое правило сохраняется при конфликте"));
      manualWarnings.add(
          "hybrid-manual: YEAR остался от правил; модель предлагает иное значение при конфликте");
      return;
    }

    if (!formalAmbiguous(source, field) && formalConfirmed(source, field, llm)) {
      finalFields.put(field, llm);
      decisions.add(decision(field, "MODEL_REPLACED_CONFIRMED", rule, llm, llm));
      return;
    }

    finalFields.put(field, rule);
    decisions.add(decision(field, "RULE_KEPT_UNCONFIRMED_MODEL", rule, llm, rule));
    manualWarnings.add(
        "hybrid-manual: "
            + field.name()
            + " остался от правил; предложение модели не подтверждено полным значением/границами");
  }

  private static void mergeSemantic(
      String source,
      ReferenceField field,
      String rule,
      String llm,
      Map<ReferenceField, String> finalFields,
      List<Decision> decisions,
      List<String> manualWarnings) {
    if (field == ReferenceField.DOCUMENT_TYPE) {
      mergeDocumentType(source, rule, llm, finalFields, decisions, manualWarnings);
      return;
    }

    if (field == ReferenceField.AUTHORS
        && !blank(rule)
        && !blank(llm)
        && !same(field, rule, llm)) {
      finalFields.put(field, rule);
      decisions.add(decision(field, "RULE_KEPT_MODEL_UNCONFIRMED", rule, llm, rule));
      manualWarnings.add(
          "hybrid-manual: AUTHORS остались от правил; модель предлагает иное значение при конфликте");
      return;
    }

    if (!blank(rule) && !blank(llm) && same(field, rule, llm)) {
      finalFields.put(field, rule);
      decisions.add(decision(field, "AGREED", rule, llm, rule));
      return;
    }

    if (!blank(rule)) {
      boolean ruleConfirmed = semanticConfirmed(source, field, rule, finalFields);
      boolean llmConfirmed =
          !blank(llm) && semanticConfirmed(source, field, llm, finalFields);
      if (!ruleConfirmed && llmConfirmed) {
        finalFields.put(field, llm);
        decisions.add(decision(field, "MODEL_REPLACED_CONFIRMED", rule, llm, llm));
        return;
      }
      finalFields.put(field, rule);
      decisions.add(
          decision(
              field,
              blank(llm) ? "RULE_KEPT_MODEL_EMPTY" : "RULE_KEPT_MODEL_UNCONFIRMED",
              rule,
              llm,
              rule));
      if (!blank(llm))
        manualWarnings.add(
            "hybrid-manual: "
                + field.name()
                + " остался от правил; предложение модели не подтверждено ролью/границами в исходной строке");
      return;
    }

    if (!blank(llm) && semanticConfirmed(source, field, llm, finalFields)) {
      finalFields.put(field, llm);
      decisions.add(decision(field, "MODEL_ADDED_CONFIRMED", rule, llm, llm));
      return;
    }

    decisions.add(decision(field, blank(llm) ? "EMPTY" : "MODEL_ADDED_UNCONFIRMED", rule, llm, ""));
    if (!blank(llm))
      manualWarnings.add(
          "hybrid-manual: " + field.name() + " не принят из модели; роль/границы не подтверждены");
  }

  private static void mergeDocumentType(
      String source,
      String rule,
      String llm,
      Map<ReferenceField, String> finalFields,
      List<Decision> decisions,
      List<String> manualWarnings) {
    if (!blank(rule) && !blank(llm) && same(ReferenceField.DOCUMENT_TYPE, rule, llm)) {
      finalFields.put(ReferenceField.DOCUMENT_TYPE, rule);
      decisions.add(
          decision(
              ReferenceField.DOCUMENT_TYPE,
              "AGREED",
              rule,
              llm,
              rule));
      return;
    }

    if (!blank(rule)) {
      boolean ruleSupported = supportedDocumentType(source, rule);
      boolean llmSupported = supportedDocumentType(source, llm);
      if (!ruleSupported && llmSupported) {
        finalFields.put(ReferenceField.DOCUMENT_TYPE, llm);
        decisions.add(
            decision(
                ReferenceField.DOCUMENT_TYPE,
                "MODEL_REPLACED_CONFIRMED",
                rule,
                llm,
                llm));
        return;
      }
      finalFields.put(ReferenceField.DOCUMENT_TYPE, rule);
      decisions.add(
          decision(
              ReferenceField.DOCUMENT_TYPE,
              blank(llm) ? "RULE_KEPT_MODEL_EMPTY" : "RULE_KEPT_MODEL_UNCONFIRMED",
              rule,
              llm,
              rule));
      if (!blank(llm))
        manualWarnings.add(
            "hybrid-manual: DOCUMENT_TYPE остался от правил; категория модели не подтверждена допустимым значением и контекстом");
      return;
    }

    if (supportedDocumentType(source, llm)) {
      finalFields.put(ReferenceField.DOCUMENT_TYPE, llm);
      decisions.add(
          decision(
              ReferenceField.DOCUMENT_TYPE,
              "MODEL_ADDED_CONFIRMED",
              rule,
              llm,
              llm));
      return;
    }

    decisions.add(
        decision(
            ReferenceField.DOCUMENT_TYPE,
            blank(llm) ? "EMPTY" : "MODEL_ADDED_UNCONFIRMED",
            rule,
            llm,
            ""));
    if (!blank(llm))
      manualWarnings.add(
          "hybrid-manual: DOCUMENT_TYPE не принят из модели; нет подтверждения допустимой категории");
  }

  private static void mergePageMeaning(
      String source,
      Map<ReferenceField, String> rules,
      Map<ReferenceField, String> model,
      Map<ReferenceField, String> finalFields,
      List<Decision> decisions,
      List<String> manualWarnings) {
    String pages = trim(finalFields.get(ReferenceField.PAGES));
    String ruleMeaning = trim(rules.get(ReferenceField.PAGE_MEANING));
    String modelMeaning = trim(model.get(ReferenceField.PAGE_MEANING));
    if (blank(pages)) {
      if (!blank(ruleMeaning) || !blank(modelMeaning))
        manualWarnings.add(
            "hybrid-manual: PAGE_MEANING не сохранён, так как PAGES отсутствует");
      decisions.add(
          decision(
              ReferenceField.PAGE_MEANING,
              "PAGE_MEANING_DROPPED_NO_PAGES",
              ruleMeaning,
              modelMeaning,
              ""));
      return;
    }

    boolean ruleValid = !blank(ruleMeaning) && PAGE_MEANINGS.contains(ruleMeaning);
    boolean modelValid = !blank(modelMeaning) && PAGE_MEANINGS.contains(modelMeaning);
    String output = outputContext(source);
    boolean pagesEvidence =
        markerMatches(output, PAGES_MARKER, ReferenceField.PAGES, pages);
    boolean extentEvidence =
        markerMatches(output, EXTENT_MARKER, ReferenceField.PAGES, pages);
    String pagesMeaning = pagesEvidence ? "Указатель страниц" : null;
    String extentMeaning = extentEvidence ? "Общий объём" : null;
    String selected = null;
    String sourceName = null;
    if (ruleValid
        && (Objects.equals(ruleMeaning, pagesMeaning)
            || Objects.equals(ruleMeaning, extentMeaning))) {
      selected = ruleMeaning;
      sourceName = "RULES";
    } else if (modelValid
        && (Objects.equals(modelMeaning, pagesMeaning)
            || Objects.equals(modelMeaning, extentMeaning))) {
      selected = modelMeaning;
      sourceName = "MODEL";
    } else if (pagesEvidence && extentEvidence) {
      selected = null;
    } else if (pagesEvidence) {
      selected = pagesMeaning;
      sourceName = "RAW";
    } else if (extentEvidence) {
      selected = extentMeaning;
      sourceName = "RAW";
    }
    if (selected == null) {
      if (ruleValid || modelValid || (pagesEvidence && extentEvidence))
        manualWarnings.add(
            "hybrid-manual: PAGE_MEANING не принят, так как предложенная роль не подтверждена однозначным значением PAGES в исходной строке");
      decisions.add(
          decision(
              ReferenceField.PAGE_MEANING,
              "PAGE_MEANING_EMPTY",
              ruleMeaning,
              modelMeaning,
              ""));
      return;
    }
    finalFields.put(ReferenceField.PAGE_MEANING, selected);
    decisions.add(
        decision(
            ReferenceField.PAGE_MEANING,
            "PAGE_MEANING_DERIVED",
            ruleMeaning,
            modelMeaning,
            selected,
            "источник: " + sourceName
                + (sourceName.equals("RULES") ? " (подтверждено RAW)" : "")));
  }

  private static boolean formalConfirmed(String source, ReferenceField field, String value) {
    if (blank(value)) return false;
    String output = outputContext(source);
    return switch (field) {
      case VOLUME -> markerMatches(output, VOLUME_MARKER, field, value);
      case ISSUE ->
          !regulatoryNumberScope(source)
              && markerMatches(output, ISSUE_MARKER, field, value);
      case PAGES ->
          markerMatches(output, PAGES_MARKER, field, value)
              || markerMatches(output, EXTENT_MARKER, field, value);
      case URL -> urlMatches(source, value);
      case DOI -> doiMatches(source, value);
      case ISBN -> isbnMatches(source, value);
      case EDN -> ednMatches(source, value);
      case ACCESS_DATE -> accessDateMatches(source, value);
      case YEAR -> yearConfirmed(source, value);
      default -> false;
    };
  }

  private static boolean formalAmbiguous(String source, ReferenceField field) {
    String output = outputContext(source);
    return switch (field) {
      case VOLUME -> markerValues(output, VOLUME_MARKER, field).size() > 1;
      case ISSUE -> markerValues(output, ISSUE_MARKER, field).size() > 1;
      case YEAR -> yearMarkerValues(source).size() > 1;
      case PAGES -> {
        Set<String> values = markerValues(output, PAGES_MARKER, field);
        values.addAll(markerValues(output, EXTENT_MARKER, field));
        yield values.size() > 1;
      }
      default -> false;
    };
  }

  private static Set<String> markerValues(
      String source, Pattern pattern, ReferenceField field) {
    Set<String> values = new HashSet<>();
    Matcher matcher = pattern.matcher(source);
    while (matcher.find()) {
      String comparable = comparable(field, matcher.group(1).replaceAll("\\s+", " ").strip());
      if (!comparable.isEmpty()) values.add(comparable);
    }
    return values;
  }

  private static boolean markerMatches(
      String source, Pattern pattern, ReferenceField field, String value) {
    Matcher matcher = pattern.matcher(source);
    while (matcher.find()) {
      String candidate = matcher.group(1).replaceAll("\\s+", " ").strip();
      if (comparable(field, candidate).equals(comparable(field, value))) return true;
    }
    return false;
  }

  private static boolean urlMatches(String source, String value) {
    Matcher matcher = URL_MARKER.matcher(source);
    while (matcher.find()) {
      if (comparable(ReferenceField.URL, RulesCitationParser.trimTerminal(matcher.group()))
          .equals(comparable(ReferenceField.URL, value))) return true;
    }
    return false;
  }

  private static boolean doiMatches(String source, String value) {
    Matcher matcher = DOI_MARKER.matcher(source);
    while (matcher.find()) {
      if (comparable(ReferenceField.DOI, RulesCitationParser.trimTerminal(matcher.group()))
          .equals(comparable(ReferenceField.DOI, value))) return true;
    }
    return false;
  }

  private static boolean isbnMatches(String source, String value) {
    Matcher matcher = ISBN_MARKER.matcher(source);
    return matcher.find() && comparable(ReferenceField.ISBN, matcher.group(1)).equals(comparable(ReferenceField.ISBN, value));
  }

  private static boolean ednMatches(String source, String value) {
    Matcher matcher = EDN_MARKER.matcher(source);
    return matcher.find() && comparable(ReferenceField.EDN, matcher.group(1)).equals(comparable(ReferenceField.EDN, value));
  }

  private static boolean accessDateMatches(String source, String value) {
    Matcher matcher = ACCESS_DATE_MARKER.matcher(source);
    while (matcher.find()) {
      try {
        String candidate =
            LocalDate.parse(
                    matcher.group(1),
                    DateTimeFormatter.ofPattern("dd.MM.uuuu")
                        .withResolverStyle(ResolverStyle.STRICT))
                .toString();
        if (comparable(ReferenceField.ACCESS_DATE, candidate)
            .equals(comparable(ReferenceField.ACCESS_DATE, value))) return true;
      } catch (java.time.DateTimeException ignored) {
        // Strict parse: invalid source date is not confirmation.
      }
    }
    return false;
  }

  private static boolean yearConfirmed(String source, String value) {
    if (!value.matches("(?:1[5-9]\\d{2}|20\\d{2})")) return false;
    Matcher matcher = YEAR_MARKER.matcher(yearContext(source));
    while (matcher.find()) {
      String candidate = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
      if (candidate != null && candidate.equals(value)) return true;
    }
    return false;
  }

  private static String yearContext(String source) {
    String context = outputContext(source);
    context = ACCESS_DATE_MARKER.matcher(context).replaceAll(" ");
    return context.replaceAll("\\s+", " ").strip();
  }

  private static Set<String> yearMarkerValues(String source) {
    Set<String> values = new HashSet<>();
    Matcher matcher = YEAR_MARKER.matcher(yearContext(source));
    while (matcher.find()) {
      String year = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
      if (year != null) values.add(year);
    }
    return values;
  }

  private static boolean documentTypeSupported(String source, String value) {
    String lower = source.toLowerCase(Locale.ROOT);
    return switch (value) {
      case "Книга" ->
          lower.contains("книга")
              || lower.contains("монограф")
              || lower.contains("учеб")
              || lower.contains("пособие")
              || lower.contains("изд-во")
              || lower.contains("издательство")
              || ISBN_MARKER.matcher(source).find()
              || imprintPresent(source);
      case "Журнальная статья" ->
          hasArticleDivider(source)
              && containsAny(
                  outputContext(source).toLowerCase(Locale.ROOT),
                  "журнал",
                  "вестник",
                  "известия",
                  "бюллетень",
                  "ученые записки");
      case "Материал сборника" ->
          containsAny(lower, "сборник", "материал", "материалы", "конференц", "симпозиум", "съезд", "форум", "ежегодник", "труды");
      case "Раздел книги" ->
          containsAny(lower, "в кн.", "раздел", "глава", "часть книги");
      case "Газетная публикация" -> containsAny(lower, "газета", "газ.");
      case "Диссертация" -> containsAny(lower, "диссертац", "дис.");
      case "Автореферат диссертации" -> lower.contains("автореф");
      case "Сайт" ->
          (URL_MARKER.matcher(source).find() || DOI_MARKER.matcher(source).find())
              && containsAny(lower, "сайт", "портал", "режим доступа", "url");
      case "Сетевой документ" ->
          (URL_MARKER.matcher(source).find() || DOI_MARKER.matcher(source).find())
              && containsAny(lower, "сетевой", "электрон", "режим доступа");
      case "Нормативный акт", "Нормативный документ" ->
          containsAny(lower, "закон", "указ", "постановление", "приказ", "кодекс");
      case "Стандарт" ->
          containsAny(lower, "гост", "стандарт", "технические условия", "ту ");
      default -> false;
    };
  }

  private static boolean supportedDocumentType(String source, String value) {
    return !blank(value) && DOCUMENT_TYPES.contains(value) && documentTypeSupported(source, value);
  }

  private static boolean hasArticleDivider(String source) {
    return bibliographicSeparatorIndex(source) >= 0;
  }

  private static boolean imprintPresent(String source) {
    return Pattern.compile("(?iu)\\b(?:М\\.|Москва|СПб\\.|Санкт-Петербург)\\s*:?\\s*[^,.;]+")
        .matcher(source)
        .find();
  }

  private static boolean containsAny(String lower, String... needles) {
    for (String needle : needles) if (lower.contains(needle)) return true;
    return false;
  }

  private static boolean semanticConfirmed(
      String source,
      ReferenceField field,
      String value,
      Map<ReferenceField, String> finalFields) {
    if (blank(value)) return false;
    return switch (field) {
      case AUTHORS -> authorsConfirmed(source, value);
      case TITLE -> titleConfirmed(source, value);
      case CONTAINER_TITLE ->
          containerTitleConfirmed(source, value, trim(finalFields.get(ReferenceField.TITLE)));
      case PUBLISHER, CITY, EDITION -> false;
      default -> false;
    };
  }

  private static boolean authorsConfirmed(String source, String value) {
    String[] parts = value.split("\\|");
    StringBuilder expected = new StringBuilder();
    boolean sawNamedAuthor = false;
    for (int i = 0; i < parts.length; i++) {
      String part = parts[i].strip();
      if (etAlMarker(part)) {
        if (i != parts.length - 1 || !sawNamedAuthor) return false;
        expected.append(compact(part));
        continue;
      }
      String author = part.strip();
      String compactAuthor = compact(author);
      if (compactAuthor.isBlank()
          || editorialPhrase(compactAuthor)
          || authorRoleSuffix(author)
          || !namedAuthorWithInitials(author)) return false;
      sawNamedAuthor = true;
      expected.append(compactAuthor);
    }
    if (!sawNamedAuthor || expected.length() == 0) return false;

    String expectedCompact = expected.toString();
    String sourceCompact = compact(source);
    if (!sourceCompact.startsWith(expectedCompact)) return false;
    int end = authorPrefixEnd(source, expectedCompact);
    if (end < 0) return false;
    if (end < source.length() && Character.isLetterOrDigit(source.charAt(end))) return false;
    if (hasTrailingAuthorSeparator(source, end)) return false;
    if (hasEtAlPart(parts) && !etAlMarkerInSourcePrefix(source, end)) return false;
    return !editorialRoleAfter(source, end);
  }

  private static boolean hasEtAlPart(String[] parts) {
    for (String part : parts) {
      if (etAlMarker(part.strip())) return true;
    }
    return false;
  }

  private static boolean etAlMarker(String author) {
    return Pattern.compile("(?iu)^\\s*\\[\\s*и\\s+др\\s*\\.?\\s*\\]\\s*$")
        .matcher(author)
        .matches();
  }

  private static boolean namedAuthorWithInitials(String author) {
    return Pattern.compile("(?iu)^\\s*\\p{Lu}[\\p{L}'’\\-]+(?:\\s+\\p{Lu}\\.\\s*){1,3}\\s*$")
        .matcher(author)
        .matches();
  }

  private static boolean etAlMarkerInSourcePrefix(String source, int end) {
    String prefix = source.substring(0, Math.min(end + 8, source.length()));
    return Pattern.compile("(?iu)\\[\\s*и\\s+др\\s*\\.?\\s*\\]").matcher(prefix).find();
  }

  private static int authorPrefixEnd(String source, String expectedCompact) {
    int remaining = expectedCompact.length();
    for (int i = 0; i < source.length(); i++) {
      if (Character.isLetterOrDigit(source.charAt(i))) {
        remaining--;
        if (remaining == 0) return i + 1;
      }
    }
    return -1;
  }

  private static boolean hasTrailingAuthorSeparator(String source, int end) {
    int cursor = end;
    while (cursor < source.length()) {
      char ch = source.charAt(cursor);
      if (Character.isWhitespace(ch) || ch == '.') {
        cursor++;
        continue;
      }
      return ch == ',' || ch == ';';
    }
    return false;
  }

  private static boolean editorialRoleAfter(String source, int end) {
    Matcher word =
        Pattern.compile("(?iu)[\\p{L}]+(?:-[\\p{L}]+)*").matcher(source.substring(end));
    if (!word.find()) return false;
    String first = word.group().toLowerCase(Locale.ROOT);
    if (Set.of("ред", "редактор", "редакторы", "сост", "составитель", "составители", "составителя")
        .contains(first)) return true;
    if (!first.equals("под") || !word.find()) return false;
    String second = word.group().toLowerCase(Locale.ROOT);
    return second.equals("ред") || second.startsWith("редак");
  }

  private static boolean authorRoleSuffix(String author) {
    return Pattern.compile(
            "(?iu)\\((?:сост\\.?|составител\\p{L}*|ред\\.?|редактор\\p{L}*|под\\s+ред(?:акцией)?\\.?)\\)")
        .matcher(author)
        .find();
  }

  private static boolean titleConfirmed(String source, String value) {
    String candidate = extractTitleCandidate(source);
    return !candidate.isBlank()
        && same(ReferenceField.TITLE, candidate, value);
  }

  private static String extractTitleCandidate(String source) {
    String part = titleContext(source);
    if (part.isBlank()) return "";
    String cleaned = part;
    Matcher author =
        Pattern.compile("^\\s*\\p{Lu}[\\p{L}'’\\-]+\\s+(?:\\p{Lu}\\.\\s*){1,3}")
            .matcher(cleaned);
    while (author.find()) cleaned = cleaned.substring(author.end()).strip();
    cleaned = cleaned.replaceAll("^[\\s.,;:—–-]+|[\\s.,;:—–-]+$", "");
    return cleaned;
  }

  private static boolean editorialPhrase(String normalized) {
    return Set.of("подред", "подредакцией", "ред", "сост", "составитель").contains(normalized);
  }

  private static boolean containerTitleConfirmed(
      String source, String value, String titleValue) {
    String container = containerContext(source);
    if (container.isBlank()) return false;
    if (!blank(titleValue) && same(ReferenceField.TITLE, titleValue, value)) return false;
    return same(ReferenceField.CONTAINER_TITLE, container, value);
  }

  private static String titleContext(String source) {
    int slash = bibliographicSeparatorIndex(source);
    return (slash >= 0 ? source.substring(0, slash) : source).strip();
  }

  private static String containerContext(String source) {
    int slash = bibliographicSeparatorIndex(source);
    if (slash < 0) return "";
    String publication = outputContext(source);
    String[] parts =
        publication.split(
            "(?iu)(?:\\s*/\\s*|[.,]\\s*(?=(?:1[5-9]\\d{2}|20\\d{2})\\b)|\\s*[.—–]\\s*(?=(?:Т\\.|T\\.|№|С\\.|C\\.|Вып\\.)))",
            2);
    return parts.length == 0 ? "" : parts[0].strip();
  }

  private static String outputContext(String source) {
    int slash = bibliographicSeparatorIndex(source);
    String context = slash >= 0 ? source.substring(slash + 2) : source;
    context = URL_MARKER.matcher(context).replaceAll(" ");
    context = DOI_MARKER.matcher(context).replaceAll(" ");
    return context.replaceAll("\\s+", " ").strip();
  }

  private static int bibliographicSeparatorIndex(String source) {
    int cursor = 0;
    while (cursor < source.length()) {
      int slash = source.indexOf("//", cursor);
      if (slash < 0) return -1;
      if (isSchemeSeparatorAt(source, slash) || isInsideUrl(source, slash)) {
        cursor = slash + 2;
        continue;
      }
      return slash;
    }
    return -1;
  }

  private static boolean isSchemeSeparatorAt(String source, int slash) {
    Matcher matcher = SCHEME_MARKER.matcher(source);
    while (matcher.find()) {
      if (matcher.end() == slash + 2) return true;
      if (matcher.start() > slash) break;
    }
    return false;
  }

  private static boolean isInsideUrl(String source, int slash) {
    Matcher matcher = URL_MARKER.matcher(source);
    while (matcher.find()) {
      if (matcher.start() <= slash && slash < matcher.end()) return true;
      if (matcher.start() > slash) break;
    }
    return false;
  }

  private static boolean regulatoryNumberScope(String source) {
    String lower = source.toLowerCase(Locale.ROOT);
    if (!containsAny(
        lower, "закон", "указ", "постановление", "приказ", "кодекс", "гост", "стандарт", "технические условия"))
      return false;
    int slash = bibliographicSeparatorIndex(source);
    if (slash >= 0
        && containsAny(
            source.substring(slash + 2).toLowerCase(Locale.ROOT),
            "журнал",
            "вестник",
            "известия",
            "бюллетень",
            "ученые записки",
            "сборник",
            "конференц")) return false;
    return true;
  }

  private static String compact(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFKC)
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{N}]", "");
  }

  private static boolean same(ReferenceField field, String left, String right) {
    return comparable(field, left).equals(comparable(field, right));
  }

  private static String comparable(ReferenceField field, String value) {
    if (value == null || value.isBlank()) return "";
    return switch (field) {
      case ISBN -> value.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
      case EDN -> value.strip().toUpperCase(Locale.ROOT);
      case PAGES, ACCESS_DATE, URL, DOI, DOCUMENT_TYPE -> FieldNormalization.normalize(field, value);
      case PAGE_MEANING -> value.strip();
      default -> FieldNormalization.normalize(field, value);
    };
  }

  private static String trim(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  private static Decision decision(
      ReferenceField field,
      String action,
      String rule,
      String llm,
      String result) {
    return new Decision(field, action, rule, llm, result, null);
  }

  private static Decision decision(
      ReferenceField field,
      String action,
      String rule,
      String llm,
      String result,
      String note) {
    return new Decision(field, action, rule, llm, result, note);
  }

  record Merge(
      Map<ReferenceField, String> fields,
      List<Decision> decisions,
      List<String> manualWarnings) {
    Merge {
      fields = Map.copyOf(fields);
      decisions = List.copyOf(decisions);
      manualWarnings = List.copyOf(manualWarnings);
    }
  }

  record Decision(
      ReferenceField field,
      String action,
      String ruleValue,
      String modelValue,
      String finalValue,
      String note) {}
}
