# Internal bibliographic source (W09 and W12)

`BibliographicSource` is the internal `citation-source-v1` contract, shared by manual input,
metadata import and the existing 17-field research boundary. It is not a new HTTP body.
The object contains `modelVersion`, optional `sourceType`, and `fields`.

## Stable source codes

`BibliographicSource` owns the registry. It accepts the codes themselves and the exact labels
below, ignoring case and normalizing Unicode whitespace as in the short formatter.

| Code | Labels |
|---|---|
| `book` | Книга, Сетевая книга |
| `book-chapter` | Глава книги, Раздел книги |
| `journal-article` | Журнальная статья, Статья из журнала, Сетевая журнальная статья |
| `newspaper-article` | Газетная публикация |
| `collection-article` | Материал сборника, Статья из сборника, Crossref `proceedings-article` |
| `thesis` | Диссертация |
| `abstract` | Автореферат, Автореферат диссертации |
| `patent` | Патент |
| `regulation` | Нормативный документ, Нормативный акт, Закон |
| `standard` | Стандарт |
| `internet-resource` | Сайт, Интернет-ресурс, Электронный ресурс, Сетевой ресурс, `website` |

A generic label retains its classification. For example, «Материал сборника» resolves to
`collection-article`. «Сетевой документ» and other unresolved labels yield null and are
retained verbatim in the legacy remainder. The registry uses the explicit type label as its
only input.

## Source fields

The closed dictionary has 26 optional string fields:

| Group | Fields |
|---|---|
| Authorship and title | authors, authorFull, title, containerTitle |
| Publication | year, volume, issue, city, publisher, edition |
| Pagination | pages, pageMeaning (`extent` or `locator`), articleNumber |
| Identifiers and source network facts | isbn, doi, edn, url, accessDate |
| Thesis / abstract | degree, specialtyCode |
| Patent | country, patentNumber, publishDate |
| Regulation | regulationType, approvalDate, number |

Year, numbers, identifiers and specialty codes are strings; leading zeros, literal volumes and
raw invalid predictions are retained. Null/blank input becomes absence; nonblank values are not
trimmed or author-normalized during transport. Dates should be ISO YYYY-MM-DD; recognized
research dd.MM.yyyy is converted to ISO. Invalid dates/years/ISBN/DOI remain text with diagnostics,
not reconstructed from gold. Form-specific validation/readiness is still handled by the existing
formatter. Neither a missing field nor a transport diagnostic changes the original prediction.
`SourceEnvelope` retains the complete source, optional import origin, diagnostics and an optional
`research-fields-v1` legacy remainder for unresolved DOCUMENT_TYPE/PAGE_MEANING only.
There is no full input snapshot or extra persistence layer.

## Mappings and boundaries

- Manual author → authors; journal/collection → containerTitle; documentType → regulationType.
  authorFull, degree, specialtyCode and all patent/regulation fields stay separate. Conflicting
  aliases fail explicitly. Manual page-count inputs have extent, article page inputs have locator.
- `SourceAdapters.manual(type, values, config)` accepts exactly the old form keys and text/integral
  JSON inputs. `manualView` produces a narrower read-only view for the existing configurable formatter.
- All 17 `ReferenceField` values map explicitly in `SourceAdapters.research`. Existing parser
  interfaces/prompts, evaluation normalization and run formats are unchanged. The typed remainder
  retains unresolved type and page role values.
- `researchView` returns the enum map **and** `unrepresented` field names. It is not a lossless
  standalone export when e.g. degree, authorFull or articleNumber is present. Keep the envelope.
- Crossref/Open Library build the full source before the legacy import view. Crossref books retain
  their known DOI internally. Crossref page and article-number remain separate; both are retained
  when both exist. A provider URL belongs to origin, not automatically to source.url/context.url.
- `CitationFormatter.formatSource` and `SharedCitationFormatter.formatSource` return the original
  complete envelope alongside the result. A narrow view or formatted string never replaces it.
  The shared source entry explicitly reports extra fields unsupported by its short policy; it does
  not invent new thesis/patent/regulation formatting rules.
- The legacy shared entry keeps the original type and page-role labels in its formatting view.
  The registry tracks the exact alias subset supported by `shared-short-v1`. For example, a
  standard can return `source_type: "standard"` with the existing `NEEDS_REVIEW` status.

The HTTP format and import routes select the existing form templates through
`CitationFormattingService.ConfiguredRules`. The profile route also dispatches through this
service to the legacy short-profile formatter. Its structured `format` and `formatList` entry
points accept an explicit validation date. [Rules and internal API](API.md#внутренний-модуль-оформления-структурированных-источников).

A Crossref chapter carries
`source_type: "book-chapter"` and `template_type: "collection-article"` in its import response.
The frontend selects the existing collection template and submits the original chapter code to
`/api/format/`. A proceedings article uses the code `collection-article`. The manual schema
continues to expose eight templates. Import responses retain their previous empty field keys and
pages=article-number fallback for templates without a separate `articleNumber` field, including
previous formatting in the starter schema. When the schema exposes `articleNumber`, the two
fields retain their separate roles, including validation of required pages. This legacy
presentation is derived from the full source by the configured formatter, while the import
response also restores the existing empty field keys. The canonical model keeps the article number
and pages separate. The new internal shared source entry reports articleNumber as unsupported and
never silently treats it as pages. The three HTTP formatting responses also expose the
work title (`title`), canonical type (`source_type`) and formatted text (`formatted`) as
independent members. The title is read directly from the complete source, including when
public form fields or the formatter do not expose it. An absent or whitespace-only title
yields JSON `null`. No `source` property or new route has been added to the API.

## Context and research isolation

`SharedCitationFormatter.Context` remains separate: profile, selected url/accessDate,
hostingResource, republicationNote, paginationPreserved, accessNote. Source URL/date facts
are not copied into it. Origin metadata is also separate. Source fields and the typed remainder
cannot contain expectedFields, expectedCitation, dataset split or expert decisions. A parser
continues to receive only ParserInput(id, rawCitation); the formatter never receives a gold object.

The TypeScript `SourceType` in `frontend/src/source.ts` lists the same eleven codes.
`Imported` and `Formatted` in `frontend/src/api.ts` use `SourceType | null` for `source_type`.
The `Field`, `Schema` and `Values` types describe the dynamic form projection.
