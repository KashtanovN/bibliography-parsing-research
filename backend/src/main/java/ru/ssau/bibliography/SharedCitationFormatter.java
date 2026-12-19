package ru.ssau.bibliography;

import static ru.ssau.bibliography.research.ReferenceField.*;

import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import org.springframework.stereotype.Component;
import ru.ssau.bibliography.research.ReferenceField;

/**
 * One controlled short-reference policy for all extraction methods. No gold, raw text or lookups.
 */
@Component
public final class SharedCitationFormatter {
  public static final String VERSION = "shared-short-v1";
  private final Clock clock;

  public SharedCitationFormatter(Clock clock) {
    this.clock = clock;
  }

  Clock clock() { return clock; }

  public enum Profile {
    GOST705("gost-7-0-5-2008", "ГОСТ Р 7.0.5–2008"),
    GOST108("gost-7-0-108-2022", "ГОСТ Р 7.0.108–2022");
    private final String id, label;

    Profile(String id, String label) {
      this.id = id;
      this.label = label;
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public static Profile parse(String value) {
      if (value != null)
        for (Profile p : values()) {
          String normalized = value.strip().replace('—', '-').replace('–', '-');
          if (p.id.equals(normalized)
              || p.name().equals(normalized)
              || p.label.replace('–', '-').equals(normalized)) return p;
        }
      throw new IllegalArgumentException(
          "Выберите профиль ГОСТ Р 7.0.5–2008 или ГОСТ Р 7.0.108–2022");
    }
  }

  public record Context(
      Profile profile,
      String url,
      LocalDate accessDate,
      String hostingResource,
      String republicationNote,
      Boolean paginationPreserved,
      String accessNote) {
    public Context {
      if (profile == null) throw new IllegalArgumentException("Не выбран профиль");
      url = clean(url);
      hostingResource = clean(hostingResource);
      republicationNote = clean(republicationNote);
      accessNote = clean(accessNote);
      Map<String, String> issues = new LinkedHashMap<>();
      Map.of("context.url", url, "context.hostingResource", hostingResource,
          "context.republicationNote", republicationNote, "context.accessNote", accessNote)
          .forEach((name, value) -> {
            if (value.length() > 4000) issues.put(name, ContextLengthException.MESSAGE);
          });
      if (!issues.isEmpty()) throw new ContextLengthException(issues);
    }

    public Context(Profile profile, String url, LocalDate date) {
      this(profile, url, date, "", "", null, "");
    }
  }

  /** Identifies invalid user input without catching unrelated formatting failures. */
  static final class ContextLengthException extends IllegalArgumentException {
    private static final String MESSAGE = "Слишком длинное значение контекста";
    private final Map<String, String> issues;

    ContextLengthException(Map<String, String> issues) {
      super(MESSAGE);
      this.issues = Map.copyOf(issues);
    }

    Map<String, String> issues() { return issues; }
  }

  public record Result(
      String formatterVersion,
      String profile,
      String profileLabel,
      String status,
      String formatted,
      Map<String, String> issues,
      List<String> warnings,
      Context context) {
    public Result {
      issues = Map.copyOf(issues);
      warnings = List.copyOf(warnings);
    }
  }

  private enum Kind {
    BOOK,
    JOURNAL,
    COLLECTION,
    WEBSITE,
    REGULATION,
    THESIS,
    ABSTRACT,
    UNKNOWN
  }

  public record SourceResult(SourceEnvelope source, Result formatting) {}

  /** Legacy entry preserves shared-short-v1 output, including its original type aliases. */
  public Result format(Map<ReferenceField, String> input, Context context) {
    return formatLegacySource(input, context).formatting();
  }

  /** Retains the classified source alongside the unchanged shared-short-v1 result. */
  SourceResult formatLegacySource(Map<ReferenceField, String> input, Context context) {
    Objects.requireNonNull(input, "Поля не переданы");
    return formatLegacySource(SourceAdapters.research(input), input, context, LocalDate.now(clock));
  }

  SourceResult formatLegacySource(SourceEnvelope source, Map<ReferenceField, String> input,
      Context context, LocalDate date) {
    Map<ReferenceField, String> view = new EnumMap<>(ReferenceField.class);
    view.putAll(SourceAdapters.researchView(source).fields());
    // Keep old unsupported aliases and page labels exactly as the legacy policy interpreted them.
    for (ReferenceField key : List.of(DOCUMENT_TYPE, PAGE_MEANING)) {
      if (input.get(key) != null) view.put(key, input.get(key));
    }
    return formatSource(source, context, view, false, date);
  }

  /** Full internal entry: unsupported extra fields remain available and are explicitly reported. */
  public SourceResult formatSource(SourceEnvelope source, Context context) {
    return formatSource(source, context, LocalDate.now(clock));
  }

  SourceResult formatSource(SourceEnvelope source, Context context, LocalDate date) {
    return formatSource(source, context, SourceAdapters.researchView(source).fields(), true, date);
  }

  private SourceResult formatSource(
      SourceEnvelope source, Context context, Map<ReferenceField, String> view, boolean fullInput, LocalDate date) {
    Result result = formatLegacy(view, context, date);
    if (fullInput) {
      Map<String, String> issues = new LinkedHashMap<>(result.issues());
      source.diagnostics().forEach(d -> issues.put(d.path(), d.message()));
      SourceAdapters.researchView(source).unrepresented().forEach(name -> issues.put(
          "fields." + name, "Реквизит сохранён, но не поддержан кратким профилем: " + name));
      if (Set.of("thesis", "abstract").contains(source.source().sourceType() == null
          ? "" : source.source().sourceType()))
        issues.put(DOCUMENT_TYPE.name(),
            "Реквизиты сохранены в источнике; правила краткого профиля для диссертации требуют уточнения");
      result = new Result(result.formatterVersion(), result.profile(), result.profileLabel(),
          issues.isEmpty() ? "FORMATTED" : "NEEDS_REVIEW", result.formatted(), issues,
          result.warnings(), context);
    }
    return new SourceResult(source, result);
  }

  private Result formatLegacy(Map<ReferenceField, String> input, Context context, LocalDate date) {
    Objects.requireNonNull(input, "Поля не переданы");
    Objects.requireNonNull(context, "Контекст не передан");
    EnumMap<ReferenceField, String> fields = new EnumMap<>(ReferenceField.class);
    Map<String, String> issues = new LinkedHashMap<>();
    List<String> warnings = new ArrayList<>();
    input.forEach(
        (key, value) -> {
          String text = clean(value);
          if (text.length() > 4000 || text.chars().anyMatch(c -> Character.isISOControl(c)))
            issues.put(key.name(), "Недопустимое или слишком длинное значение");
          else if (!text.isEmpty()) fields.put(key, text);
        });
    Kind kind = kind(fields.get(DOCUMENT_TYPE));
    boolean network = context.profile() == Profile.GOST108;
    if (kind == Kind.UNKNOWN)
      issues.put(
          DOCUMENT_TYPE.name(), "Вид документа не определён или не поддержан кратким профилем");
    String title = get(fields, TITLE);
    if (title.isEmpty())
      issues.put(TITLE.name(), "Нет заглавия: оно не восстанавливается из эталона или URL");
    String year = get(fields, YEAR);
    if (!year.isEmpty()
        && (!year.matches("[0-9]{4}")
            || Integer.parseInt(year) < 1000
            || Integer.parseInt(year) > date.getYear() + 5)) {
      issues.put(YEAR.name(), "Некорректный год");
      year = "";
    }
    if (!network
        && Set.of(Kind.BOOK, Kind.JOURNAL, Kind.COLLECTION).contains(kind)
        && year.isEmpty())
      issues.put(YEAR.name(), "Для принятого краткого профиля нужны выходные данные с годом");
    String container = get(fields, CONTAINER_TITLE);
    if (Set.of(Kind.JOURNAL, Kind.COLLECTION).contains(kind) && container.isEmpty())
      issues.put(CONTAINER_TITLE.name(), "Нет названия содержащего издания");
    String city = get(fields, CITY), publisher = get(fields, PUBLISHER);
    if (!network && kind == Kind.BOOK) {
      if (city.isEmpty())
        issues.put(CITY.name(), "Нет места издания в данных для принятого профиля книги");
      if (publisher.isEmpty())
        issues.put(PUBLISHER.name(), "Нет издателя в данных для принятого профиля книги");
    }
    if (network) city = expandCity(city, warnings);
    if (kind == Kind.THESIS || kind == Kind.ABSTRACT)
      issues.put(
          DOCUMENT_TYPE.name(),
          "В 17-полевой схеме нет степени и специальности: реквизиты диссертации требуют"
              + " уточнения");
    if (kind == Kind.WEBSITE && !network)
      issues.put(
          "profile",
          "Для сайта в принятом исследовательском профиле выберите 7.0.108 с явным URL и датой");
    if (network) {
      if (!validUrl(context.url()))
        issues.put("context.url", "Для выбранной сетевой версии нужен корректный HTTP(S) URL");
      if (context.accessDate() == null)
        issues.put(
            "context.accessDate", "Для принятого сетевого профиля нужна явная дата обращения");
      else if (context.accessDate().isAfter(date))
        issues.put("context.accessDate", "Дата обращения не может быть в будущем");
    } else if (!context.url().isEmpty() || context.accessDate() != null)
      warnings.add(
          "Сетевой контекст не выводится в выбранном кратком профиле 7.0.5; профиль автоматически"
              + " не менялся");
    if (!context.republicationNote().isEmpty() && !network)
      warnings.add("Примечание о сетевой републикации не применяется к выбранному профилю 7.0.5");
    List<String> authors = authors(get(fields, AUTHORS));
    boolean incomplete = authors.removeIf(s -> s.matches("(?iu)\\[?и\\s*др\\.?]?"));
    String head = title;
    if (!authors.isEmpty()) {
      if (authors.size() <= 3 && !incomplete)
        head =
            String.join(", ", authors.stream().map(SharedCitationFormatter::headingName).toList())
                + " "
                + title;
      else
        head =
            title
                + " / "
                + String.join(
                    ", ",
                    authors.stream().map(SharedCitationFormatter::responsibilityName).toList())
                + (incomplete ? " [и др.]" : "");
    }
    if (authors.isEmpty() && incomplete)
      issues.put(AUTHORS.name(), "Есть указание «и др.», но не указан ни один автор");
    if (kind == Kind.WEBSITE
        && !title.isEmpty()
        && !title.toLowerCase(Locale.ROOT).matches(".*(?:^|[ :])сайт[.!?]?$")) head += " : сайт";
    if (kind == Kind.THESIS && !title.toLowerCase(Locale.ROOT).contains("дис")) head += " : дис.";
    if (kind == Kind.ABSTRACT && !title.toLowerCase(Locale.ROOT).contains("автореф"))
      head += " : автореф. дис.";
    String edition = get(fields, EDITION);
    if (kind == Kind.REGULATION) {
      if (!edition.isEmpty() && !title.contains(edition)) head += " : " + edition;
      edition = "";
    }
    if (!container.isEmpty()) head += " // " + container;
    List<String> blocks = new ArrayList<>();
    if (!head.isBlank()) blocks.add(sentence(head));
    if (!edition.isEmpty()) blocks.add("— " + sentence(edition));
    if (kind == Kind.JOURNAL) {
      if (!year.isEmpty()) blocks.add("— " + year + ".");
    } else {
      String imprint =
          String.join(
              " : ",
              java.util.stream.Stream.of(city, publisher).filter(v -> !v.isEmpty()).toList());
      if (!year.isEmpty()) imprint += (imprint.isEmpty() ? "" : ", ") + year;
      if (!imprint.isEmpty()) blocks.add("— " + sentence(imprint));
    }
    if (!get(fields, VOLUME).isEmpty()) blocks.add("— Т. " + sentence(get(fields, VOLUME)));
    if (!get(fields, ISSUE).isEmpty())
      blocks.add("— " + (kind == Kind.COLLECTION ? "Вып. " : "№ ") + sentence(get(fields, ISSUE)));
    String pages = get(fields, PAGES), pageMeaning = get(fields, PAGE_MEANING);
    if (!pages.isEmpty()) {
      if (network && Boolean.FALSE.equals(context.paginationPreserved()))
        warnings.add("Пагинация в выбранной сетевой версии не сохранена; страницы не выведены");
      else if (!pageMeaning.equals("Указатель страниц") && !pageMeaning.equals("Общий объём"))
        issues.put(
            PAGE_MEANING.name(),
            "Роль страниц не установлена: число не выводится с угаданным обозначением");
      else {
        String normalized = pages.replaceAll("(?<=\\d)\\s*[-–—−]\\s*(?=\\d)", "–");
        if (pageMeaning.equals("Общий объём") && !normalized.matches("[1-9][0-9]*"))
          issues.put(PAGES.name(), "Общий объём должен быть положительным числом страниц");
        else
          blocks.add(
              pageMeaning.equals("Общий объём")
                  ? "— " + normalized + " с."
                  : "— С. " + sentence(normalized));
      }
    }
    if (network) {
      if (!context.republicationNote().isEmpty()) {
        blocks.add(sentence(context.republicationNote()));
        if (!pages.isEmpty() && context.paginationPreserved() == null)
          issues.put(
              "context.paginationPreserved",
              "Для републикации нужно подтвердить сохранение пагинации");
      }
      if (validUrl(context.url())) {
        String address = "— URL: " + context.url();
        if (context.accessDate() != null && !context.accessDate().isAfter(date))
          address +=
              " (дата обращения: "
                  + context.accessDate().format(DateTimeFormatter.ofPattern("dd.MM.uuuu"))
                  + ")";
        blocks.add(sentence(address));
      }
      if (!context.hostingResource().isEmpty())
        blocks.add("Доступно на: " + sentence(context.hostingResource()));
      if (!context.accessNote().isEmpty())
        blocks.add("Режим доступа: " + sentence(context.accessNote()));
      warnings.add(
          "Профиль не устанавливает вид сайта и факт републикации по URL; специальные сведения о"
              + " размещении проверяются отдельно");
    }
    String text = String.join(" ", blocks);
    return new Result(
        VERSION,
        context.profile().id(),
        context.profile().label(),
        issues.isEmpty() ? "FORMATTED" : "NEEDS_REVIEW",
        text,
        issues,
        warnings,
        context);
  }

  private static Kind kind(String value) {
    String code = BibliographicSource.resolveLegacyProfileType(value);
    if (code == null) return Kind.UNKNOWN;
    return switch (code) {
      case "book" -> Kind.BOOK;
      case "journal-article" -> Kind.JOURNAL;
      case "collection-article" -> Kind.COLLECTION;
      case "internet-resource" -> Kind.WEBSITE;
      case "regulation" -> Kind.REGULATION;
      case "thesis" -> Kind.THESIS;
      case "abstract" -> Kind.ABSTRACT;
      default -> Kind.UNKNOWN;
    };
  }

  private static String clean(String value) {
    return value == null ? "" : value.replaceAll("(?U)\\s+", " ").strip();
  }

  private static String get(Map<ReferenceField, String> fields, ReferenceField key) {
    return fields.getOrDefault(key, "");
  }

  private static String sentence(String value) {
    return value.matches("(?s).*[.!?]$") ? value : value + ".";
  }

  private static boolean validUrl(String value) {
    try {
      URI uri = URI.create(value);
      return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          && uri.getRawAuthority() != null
          && !uri.getRawAuthority().isBlank()
          && !uri.getRawAuthority().startsWith(":")
          && !uri.getRawAuthority().contains("@");
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static List<String> authors(String value) {
    if (value.isEmpty()) return new ArrayList<>();
    Pattern marker = Pattern.compile("(?iu)(?:\\[и\\s+др\\.?\\]|\\bи\\s+др\\.)");
    boolean incomplete = marker.matcher(value).find();
    String normalized =
        CitationFormatter.normalizeAuthors(marker.matcher(value).replaceAll("").replace('|', ';'));
    List<String> names =
        normalized.isBlank()
            ? new ArrayList<>()
            : new ArrayList<>(
                Arrays.asList(normalized.split("\\s*;\\s*|,\\s*(?=[\\p{Lu}][\\p{L}'’\\-]+\\s)")));
    if (incomplete) names.add("[и др.]");
    return names;
  }

  private static String headingName(String value) {
    Matcher m = Pattern.compile("^(.+?)\\s+((?:\\p{L}\\.\\s*){1,3})$").matcher(value.strip());
    return m.matches() ? m.group(1).replaceAll(",+$", "") + ", " + m.group(2).strip() : value;
  }

  private static String responsibilityName(String value) {
    Matcher m = Pattern.compile("^(.+?)\\s+((?:\\p{L}\\.\\s*){1,3})$").matcher(value.strip());
    return m.matches() ? m.group(2).strip() + " " + m.group(1).replaceAll(",+$", "") : value;
  }

  private static String expandCity(String city, List<String> warnings) {
    String expanded =
        Map.of("М.", "Москва", "СПб.", "Санкт-Петербург", "Л.", "Ленинград").get(city);
    if (expanded != null) return expanded;
    if (city.contains("."))
      warnings.add(
          "Сокращённое место издания требует проверки для профиля 7.0.108; неизвестное сокращение"
              + " не раскрывается догадкой");
    return city;
  }
}
