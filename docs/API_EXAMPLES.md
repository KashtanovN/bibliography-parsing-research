# Примеры запросов и ответов REST API

[Контракт API](API.md) описывает обязательные поля, ограничения и форматы данных.
[Инструкция по развёртыванию](DEPLOYMENT.md) поможет запустить сервис с начальной схемой.

В терминале задайте адрес сервиса. Для Docker Compose с портом по умолчанию выполните

```bash
BASE_URL=http://127.0.0.1:8080
```

Выполняйте команды в том же терминале. Для отдельного Java-сервиса укажите его адрес и порт.
Опция `-i` у `curl` выводит строку статуса HTTP и заголовки перед телом ответа.
Проверьте `Content-Type` перед разбором JSON. Параметры POST передаются в теле запроса
в кодировке UTF-8. Опция `--data-binary` выбирает POST и передаёт JSON без изменений.

Все ответы HTTP 200 ниже, кроме примера с неполными данными краткого профиля, получены
в запуске GitHub Actions 51947362421 на версии `2926d58a5b0b53897d16558d880a7d31a557c135`.
Для семи запросов совпали
статусы и JSON через Compose и отдельный JAR. Порядок ключей объекта может меняться.
Для повторения сравнения с реальными каталогами используйте
[проверку Docker и JAR](DEPLOYMENT.md#сравнение-api-в-compose-и-при-запуске-jar).

## GET /api/health/

При `status: "ok"` доступна активная схема. Если сервис вернул HTTP 503, проверьте [состояние правил](#доступность-правил).

```bash
curl -sS -i -H 'Accept: application/json' "$BASE_URL/api/health/"
```

HTTP 200, `Content-Type: application/json`.

```json
{"status": "ok"}
```

## GET /api/schema/

Выберите ключ из `types` для `source_type`. В `types["internet-resource"].fields` отметка
`required: true` стоит у `title`, `url` и `accessDate`. Массив `parts` задаёт порядок
вывода, разделители, префиксы и суффиксы.

```bash
curl -sS -i -H 'Accept: application/json' "$BASE_URL/api/schema/"
```

HTTP 200, `Content-Type: application/json`.

<details>
<summary>Полное тело ответа со всеми восемью типами</summary>

```json
{
  "id": "gost-7-0-5-2008",
  "label": "ГОСТ Р 7.0.5–2008",
  "types": {
    "book": {
      "label": "Книга",
      "parts": [
        {"join": " ", "fields": ["authors", "title"], "prefix": "", "suffix": "."},
        {"join": " ", "fields": ["edition"], "prefix": "— ", "suffix": "."},
        {"join": " : ", "fields": ["city", "publisher"], "prefix": "— ", "suffix": ","},
        {"join": " ", "fields": ["year"], "prefix": "", "suffix": "."},
        {"join": " ", "fields": ["pages"], "prefix": "— ", "suffix": " с."},
        {"join": " ", "fields": ["isbn"], "prefix": "— ISBN ", "suffix": "."}
      ],
      "fields": [
        {
          "hint": "Иванов И. И.; Петров П. П. — разделяйте авторов точкой с запятой",
          "name": "authors",
          "type": "text",
          "label": "Авторы",
          "required": true
        },
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {
          "hint": "Например: 2-е изд., перераб. и доп.",
          "name": "edition",
          "type": "text",
          "label": "Сведения об издании",
          "required": false
        },
        {"name": "city", "type": "text", "label": "Город издания", "required": true},
        {"name": "publisher", "type": "text", "label": "Издательство", "required": true},
        {"name": "year", "type": "number", "label": "Год", "required": true},
        {"name": "pages", "type": "number", "label": "Количество страниц", "required": false},
        {
          "hint": "Например: 978-5-4461-1462-6",
          "name": "isbn",
          "type": "text",
          "label": "ISBN",
          "required": false
        }
      ]
    },
    "patent": {
      "label": "Патент",
      "parts": [
        {"join": " ", "fields": ["country"], "prefix": "Патент ", "suffix": ""},
        {"join": " ", "fields": ["patentNumber"], "prefix": "", "suffix": "."},
        {"join": " ", "fields": ["title"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["authors"], "prefix": "/ ", "suffix": " ;"},
        {"join": " ", "fields": ["publishDate"], "prefix": "опубл. ", "suffix": "."}
      ],
      "fields": [
        {"hint": "Например: РФ", "name": "country", "type": "text", "label": "Страна", "required": true},
        {"name": "patentNumber", "type": "text", "label": "Номер патента", "required": true},
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {
          "hint": "Иванов И. И.; Петров П. П. — разделяйте авторов точкой с запятой",
          "name": "authors",
          "type": "text",
          "label": "Авторы",
          "required": true
        },
        {"name": "publishDate", "type": "date", "label": "Дата публикации", "required": true}
      ]
    },
    "thesis": {
      "label": "Диссертация",
      "parts": [
        {"join": " ", "fields": ["author", "title"], "prefix": "", "suffix": " : дис."},
        {"join": " ", "fields": ["degree"], "prefix": "", "suffix": " наук :"},
        {"join": " ", "fields": ["specialtyCode"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["authorFull"], "prefix": "/ ", "suffix": "."},
        {"join": ", ", "fields": ["city", "year"], "prefix": "— ", "suffix": "."},
        {"join": " ", "fields": ["pages"], "prefix": "— ", "suffix": " с."}
      ],
      "fields": [
        {"name": "author", "type": "text", "label": "Автор", "required": true},
        {"name": "authorFull", "type": "text", "label": "Автор полностью", "required": true},
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {
          "name": "degree",
          "type": "select",
          "label": "Степень",
          "options": [
            "канд. техн.",
            "д-ра техн.",
            "канд. физ.-мат.",
            "д-ра физ.-мат.",
            "канд. экон.",
            "д-ра экон.",
            "канд. филол.",
            "д-ра филол.",
            "канд. пед.",
            "д-ра пед.",
            "канд. ист.",
            "д-ра ист.",
            "канд. юрид.",
            "д-ра юрид."
          ],
          "required": true
        },
        {
          "hint": "Например: 05.13.10",
          "name": "specialtyCode",
          "type": "text",
          "label": "Код специальности",
          "required": true
        },
        {"name": "city", "type": "text", "label": "Город", "required": true},
        {"name": "year", "type": "number", "label": "Год", "required": true},
        {"name": "pages", "type": "number", "label": "Количество страниц", "required": true}
      ]
    },
    "abstract": {
      "label": "Автореферат диссертации",
      "parts": [
        {"join": " ", "fields": ["author", "title"], "prefix": "", "suffix": " : автореф. дис."},
        {"join": " ", "fields": ["degree"], "prefix": "", "suffix": " наук :"},
        {"join": " ", "fields": ["specialtyCode"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["authorFull"], "prefix": "/ ", "suffix": "."},
        {"join": ", ", "fields": ["city", "year"], "prefix": "— ", "suffix": "."},
        {"join": " ", "fields": ["pages"], "prefix": "— ", "suffix": " с."}
      ],
      "fields": [
        {"name": "author", "type": "text", "label": "Автор", "required": true},
        {"name": "authorFull", "type": "text", "label": "Автор полностью", "required": true},
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {
          "name": "degree",
          "type": "select",
          "label": "Степень",
          "options": [
            "канд. техн.",
            "д-ра техн.",
            "канд. физ.-мат.",
            "д-ра физ.-мат.",
            "канд. экон.",
            "д-ра экон.",
            "канд. филол.",
            "д-ра филол.",
            "канд. пед.",
            "д-ра пед.",
            "канд. ист.",
            "д-ра ист.",
            "канд. юрид.",
            "д-ра юрид."
          ],
          "required": true
        },
        {"name": "specialtyCode", "type": "text", "label": "Код специальности", "required": true},
        {"name": "city", "type": "text", "label": "Город", "required": true},
        {"name": "year", "type": "number", "label": "Год", "required": true},
        {"name": "pages", "type": "number", "label": "Количество страниц", "required": true}
      ]
    },
    "regulation": {
      "label": "Нормативный документ",
      "parts": [
        {"join": " ", "fields": ["title"], "prefix": "", "suffix": " :"},
        {"join": " ", "fields": ["documentType"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["approvalDate"], "prefix": "от ", "suffix": ""},
        {"join": " ", "fields": ["number"], "prefix": "№ ", "suffix": "."},
        {"join": " : ", "fields": ["city", "publisher"], "prefix": "— ", "suffix": ","},
        {"join": " ", "fields": ["year"], "prefix": "", "suffix": "."}
      ],
      "fields": [
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {
          "name": "documentType",
          "type": "select",
          "label": "Тип документа",
          "options": ["Федеральный закон", "ГОСТ", "Приказ", "Постановление"],
          "required": true
        },
        {"name": "approvalDate", "type": "date", "label": "Дата утверждения", "required": true},
        {"name": "number", "type": "text", "label": "Номер", "required": true},
        {"name": "city", "type": "text", "label": "Город", "required": true},
        {"name": "publisher", "type": "text", "label": "Издательство", "required": false},
        {"name": "year", "type": "number", "label": "Год", "required": true}
      ]
    },
    "journal-article": {
      "label": "Статья из журнала",
      "parts": [
        {"join": " ", "fields": ["authors", "title"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["journal"], "prefix": "// ", "suffix": "."},
        {"join": " ", "fields": ["year"], "prefix": "— ", "suffix": "."},
        {"join": " ", "fields": ["volume"], "prefix": "— Т. ", "suffix": ","},
        {"join": " ", "fields": ["issue"], "prefix": "№ ", "suffix": "."},
        {"join": " ", "fields": ["pages"], "prefix": "— С. ", "suffix": "."},
        {"join": " ", "fields": ["doi"], "prefix": "— DOI ", "suffix": "."}
      ],
      "fields": [
        {
          "hint": "Иванов И. И.; Петров П. П. — разделяйте авторов точкой с запятой",
          "name": "authors",
          "type": "text",
          "label": "Авторы",
          "required": true
        },
        {"name": "title", "type": "text", "label": "Название статьи", "required": true},
        {"name": "journal", "type": "text", "label": "Название журнала", "required": true},
        {"name": "year", "type": "number", "label": "Год", "required": true},
        {"name": "volume", "type": "text", "label": "Том", "required": true},
        {"name": "issue", "type": "text", "label": "Номер", "required": true},
        {"hint": "Например: 45-52", "name": "pages", "type": "text", "label": "Страницы", "required": true},
        {"hint": "Например: 10.1038/nphys1170", "name": "doi", "type": "text", "label": "DOI", "required": false}
      ]
    },
    "internet-resource": {
      "label": "Интернет-ресурс",
      "parts": [
        {"join": " ", "fields": ["authors", "title"], "prefix": "", "suffix": " [Электронный ресурс]."},
        {"join": " ", "fields": ["url"], "prefix": "— URL: ", "suffix": ""},
        {"join": " ", "fields": ["accessDate"], "prefix": "(дата обращения: ", "suffix": ")."}
      ],
      "fields": [
        {
          "hint": "Иванов И. И.; Петров П. П. — разделяйте авторов точкой с запятой",
          "name": "authors",
          "type": "text",
          "label": "Авторы",
          "required": false
        },
        {"name": "title", "type": "text", "label": "Название", "required": true},
        {"name": "url", "type": "url", "label": "URL", "required": true},
        {"name": "accessDate", "type": "date", "label": "Дата обращения", "required": true}
      ]
    },
    "collection-article": {
      "label": "Статья из сборника",
      "parts": [
        {"join": " ", "fields": ["authors", "title"], "prefix": "", "suffix": ""},
        {"join": " ", "fields": ["collection"], "prefix": "// ", "suffix": "."},
        {"join": " : ", "fields": ["city", "publisher"], "prefix": "— ", "suffix": ","},
        {"join": " ", "fields": ["year"], "prefix": "", "suffix": "."},
        {"join": " ", "fields": ["pages"], "prefix": "— С. ", "suffix": "."},
        {"join": " ", "fields": ["doi"], "prefix": "— DOI ", "suffix": "."}
      ],
      "fields": [
        {
          "hint": "Иванов И. И.; Петров П. П. — разделяйте авторов точкой с запятой",
          "name": "authors",
          "type": "text",
          "label": "Авторы",
          "required": true
        },
        {"name": "title", "type": "text", "label": "Название статьи", "required": true},
        {"name": "collection", "type": "text", "label": "Название сборника", "required": true},
        {"name": "city", "type": "text", "label": "Город", "required": true},
        {"name": "publisher", "type": "text", "label": "Издательство", "required": true},
        {"name": "year", "type": "number", "label": "Год", "required": true},
        {"name": "pages", "type": "text", "label": "Страницы", "required": true},
        {"hint": "Например: 10.1038/nphys1170", "name": "doi", "type": "text", "label": "DOI", "required": false}
      ]
    }
  },
  "version": "1.0.0"
}
```

</details>

## POST /api/format/

Передайте имена из схемы в `fields`. В этом примере автор необязателен. Скопируйте готовую
ссылку из `formatted`. Поля `standard` и `version` указывают, какие правила применены.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  --data-binary '{"source_type": "internet-resource", "fields": {"title": "Пример", "url": "https://example.test", "accessDate": "2024-03-15"}}' \
  "$BASE_URL/api/format/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "title": "Пример",
  "source_type": "internet-resource",
  "formatted": "Пример [Электронный ресурс]. — URL: https://example.test (дата обращения: 15.03.2024).",
  "standard": "gost-7-0-5-2008",
  "version": "1.0.0"
}
```

## GET /api/formatting-profiles/

Выберите `profiles[].id` для параметра `profile`. Массив `fields` перечисляет имена
реквизитов кратких профилей. Регистр букв важен.

```bash
curl -sS -i -H 'Accept: application/json' "$BASE_URL/api/formatting-profiles/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "profiles": [
    {"label": "ГОСТ Р 7.0.5–2008", "id": "gost-7-0-5-2008"},
    {"label": "ГОСТ Р 7.0.108–2022", "id": "gost-7-0-108-2022"}
  ],
  "formatterVersion": "shared-short-v1",
  "fields": [
    "AUTHORS",
    "TITLE",
    "CONTAINER_TITLE",
    "YEAR",
    "VOLUME",
    "ISSUE",
    "PAGES",
    "PAGE_MEANING",
    "PUBLISHER",
    "CITY",
    "EDITION",
    "ISBN",
    "URL",
    "ACCESS_DATE",
    "DOI",
    "EDN",
    "DOCUMENT_TYPE"
  ]
}
```

## POST /api/format-profile/

Передайте реквизиты в `fields`, а адрес и дату обращения в `context`. При
`status: "FORMATTED"` и пустом `issues` прочитайте `formatted` и предупреждения `warnings`.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  --data-binary '{"profile": "gost-7-0-108-2022", "fields": {"DOCUMENT_TYPE": "Сайт", "TITLE": "Пример"}, "context": {"url": "https://example.test", "accessDate": "2024-03-15"}}' \
  "$BASE_URL/api/format-profile/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "title": "Пример",
  "source_type": "internet-resource",
  "formatterVersion": "shared-short-v1",
  "profile": "gost-7-0-108-2022",
  "profileLabel": "ГОСТ Р 7.0.108–2022",
  "status": "FORMATTED",
  "formatted": "Пример : сайт. — URL: https://example.test (дата обращения: 15.03.2024).",
  "issues": {},
  "warnings": [
    "Профиль не устанавливает вид сайта и факт републикации по URL; специальные сведения о размещении проверяются отдельно"
  ],
  "context": {
    "profile": "GOST108",
    "url": "https://example.test",
    "accessDate": "2024-03-15",
    "hostingResource": "",
    "republicationNote": "",
    "paginationPreserved": null,
    "accessNote": ""
  }
}
```

### Неполные данные в кратком профиле

При пустых объектах `fields` и `context` сервис вернул HTTP 200 с `status: "NEEDS_REVIEW"`.
Перед повторной отправкой заполните реквизиты и контекст по ключам из `issues`.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  --data-binary '{"profile": "GOST108", "fields": {}, "context": {}}' \
  "$BASE_URL/api/format-profile/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "title": null,
  "source_type": null,
  "formatterVersion": "shared-short-v1",
  "profile": "gost-7-0-108-2022",
  "profileLabel": "ГОСТ Р 7.0.108–2022",
  "status": "NEEDS_REVIEW",
  "formatted": "",
  "issues": {
    "context.url": "Для выбранной сетевой версии нужен корректный HTTP(S) URL",
    "context.accessDate": "Для принятого сетевого профиля нужна явная дата обращения",
    "DOCUMENT_TYPE": "Вид документа не определён или не поддержан кратким профилем",
    "TITLE": "Нет заглавия: оно не восстанавливается из эталона или URL"
  },
  "warnings": [
    "Профиль не устанавливает вид сайта и факт републикации по URL; специальные сведения о размещении проверяются отдельно"
  ],
  "context": {
    "profile": "GOST108",
    "url": "",
    "accessDate": null,
    "hostingResource": "",
    "republicationNote": "",
    "paginationPreserved": null,
    "accessNote": ""
  }
}
```

## POST /api/import/ по DOI

Укажите DOI в `identifier`. Сверьте сведения из `fields` с публикацией по `source_url`.
В этом ответе Crossref все обязательные поля заполнены, объект `errors` пуст и ссылка готова.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  --data-binary '{"identifier": "10.1038/nphys1170"}' \
  "$BASE_URL/api/import/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "title": "Measured measurement",
  "source_type": "journal-article",
  "template_type": "journal-article",
  "fields": {
    "authors": "Aspelmeyer M.",
    "title": "Measured measurement",
    "journal": "Nature Physics",
    "year": "2009",
    "volume": "5",
    "issue": "1",
    "pages": "11-12",
    "doi": "10.1038/nphys1170"
  },
  "provider": "Crossref",
  "source_url": "https://doi.org/10.1038/nphys1170",
  "identifier": "10.1038/nphys1170",
  "standard": "gost-7-0-5-2008",
  "version": "1.0.0",
  "formatted": "Aspelmeyer M. Measured measurement // Nature Physics. — 2009. — Т. 5, № 1. — С. 11-12. — DOI 10.1038/nphys1170.",
  "errors": {},
  "warnings": ["Проверьте импортированные сведения по первоисточнику."]
}
```

## POST /api/import/ по ISBN

Передайте ISBN строкой. В ответе Open Library книга найдена, но поле `fields.city` пусто.
При `formatted: null` заполните поля, указанные в `errors`. Для ручного оформления
передайте `template_type` как `source_type` и исправленный объект `fields` в `/api/format/`.
Сведения и доступность внешних каталогов могут измениться между запросами.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  --data-binary '{"identifier": "9780140328721"}' \
  "$BASE_URL/api/import/"
```

HTTP 200, `Content-Type: application/json`.

```json
{
  "title": "Fantastic Mr. Fox",
  "source_type": "book",
  "template_type": "book",
  "fields": {
    "authors": "Roald Dahl",
    "title": "Fantastic Mr. Fox",
    "publisher": "Puffin",
    "year": "1988",
    "pages": "96",
    "isbn": "9780140328721",
    "city": ""
  },
  "provider": "Open Library",
  "source_url": "https://openlibrary.org/isbn/9780140328721",
  "identifier": "9780140328721",
  "standard": "gost-7-0-5-2008",
  "version": "1.0.0",
  "formatted": null,
  "errors": {"city": "Заполните обязательное поле"},
  "warnings": [
    "Проверьте импортированные сведения по первоисточнику.",
    "Источник найден, но для оформления нужно заполнить или исправить отмеченные поля."
  ]
}
```

## Ошибки входных данных

Для повторения каждой строки подставьте JSON из первого столбца вместо `{}` в команде.
В примере для `/api/format/` пустой объект вызывает HTTP 400. Для остальных таблиц
замените путь на указанный в заголовке. При `detail` покажите сообщение пользователю.
При ошибке в `fields` проверьте тип значения, чтобы отличить сообщение обо всём объекте
от замечаний к отдельным реквизитам.

```bash
curl -sS -i -H 'Accept: application/json' \
  -H 'Content-Type: application/json' --data-binary '{}' "$BASE_URL/api/format/"
```

### POST /api/format/

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| `{}` | 400 | `{"detail": "Проверьте поле source_type"}` |
| `{"source_type": "book", "fields": []}` | 400 | `{"detail": "Ожидается объект с полями источника"}` |
| `{"source_type": "bad", "fields": {}}` | 400 | `{"source_type": "Выберите существующий тип источника"}` |
| `{"source_type": "book", "fields": {"z": 1, "a": 1}}` | 400 | `{"fields": "Неизвестные поля: a, z"}` |
| `{"source_type": "book", "fields": {}}` | 400 | `{"fields": {"city": "Заполните обязательное поле", "year": "Заполните обязательное поле", "title": "Заполните обязательное поле", "authors": "Заполните обязательное поле", "publisher": "Заполните обязательное поле"}}` |
| `{"source_type": "internet-resource", "fields": {"title": "Пример", "url": "https://example.test", "accessDate": "0000-01-01"}}` | 400 | `{"fields": {"accessDate": "Введите корректную дату (не позже сегодняшней для даты обращения)"}}` |

При неизвестных полях имена в строке `fields` отсортированы. Для остальных ошибок
валидации сервис возвращает объект `fields`. Например, по правилам проверки года
для книги при `year: "202"` и остальных корректных полях тело HTTP 400 имеет вид
`{"fields":{"year":"Введите четырёхзначный год издания"}}`.

### POST /api/import/

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| `{}` | 400 | `{"detail": "Проверьте поле identifier"}` |
| `{"identifier": "10.1/x"}` | 400 | `{"detail": "Укажите DOI вида 10.1038/nphys1170"}` |
| `{"identifier": "9780140328722"}` | 400 | `{"detail": "Проверьте ISBN: нужны 10 или 13 символов и верная контрольная цифра"}` |
| `{"identifier": "EDN: ABCDEF"}` | 501 | `{"detail": "Автоматический импорт eLIBRARY ID / EDN пока недоступен: требуется согласованный канал получения метаданных eLIBRARY. Используйте DOI или ручную форму."}` |

Пустая строка, неверный тип или превышение лимита длины `identifier` дают тот же
ответ, что и отсутствие поля. Для eLIBRARY ID и EDN используйте ручную форму
или DOI, если он известен.

### POST /api/format-profile/

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| `[]` | 400 | `{"detail": "Ожидается объект с profile, fields и context"}` |
| `{"extra": 1}` | 400 | `{"detail": "Неизвестное поле запроса"}` |
| `{"fields": {}, "context": {}}` | 400 | `{"detail": "Нужны profile, объект fields и объект context"}` |
| `{"profile": "GOST108", "fields": {}, "context": {"other": 1}}` | 400 | `{"detail": "Неизвестное поле контекста"}` |
| `{"profile": "bad", "fields": {}, "context": {}}` | 400 | `{"detail": "Выберите профиль ГОСТ Р 7.0.5–2008 или ГОСТ Р 7.0.108–2022"}` |
| `{"profile": "GOST108", "fields": {"unknown": "x"}, "context": {}}` | 400 | `{"detail": "No enum constant ru.ssau.bibliography.research.ReferenceField.unknown"}` |
| `{"profile": "GOST108", "fields": {"YEAR": 42}, "context": {}}` | 400 | `{"detail": "Реквизиты должны быть строками или null"}` |
| `{"profile": "GOST108", "fields": {}, "context": {"url": 1}}` | 400 | `{"detail": "Контекст должен содержать текстовые значения: url"}` |
| `{"profile": "GOST108", "fields": {}, "context": {"paginationPreserved": "true"}}` | 400 | `{"detail": "paginationPreserved должен быть boolean или null"}` |
| `{"profile": "GOST108", "fields": {}, "context": {"accessDate": "0000-01-01"}}` | 400 | `{"detail": "Введите дату обращения в формате YYYY-MM-DD (год 0001–9999)"}` |

Для слишком длинного `context.url` сформируйте тело с 4001 символом. В ответе HTTP 400
получено `{"detail":"Слишком длинное значение контекста"}`.

```bash
python3 -c 'import json; print(json.dumps({"profile":"GOST108","fields":{},"context":{"url":"x"*4001}}))' |
  curl -sS -i -H 'Accept: application/json' -H 'Content-Type: application/json' \
    --data-binary @- "$BASE_URL/api/format-profile/"
```

Для невозможной даты в `context.accessDate` обработчик передаёт сообщение Java в `detail`.
Например, для `2024-02-30` ожидается HTTP 400 с телом
`{"detail":"Text '2024-02-30' could not be parsed: Invalid date 'FEBRUARY 30'"}`.
Текст диагностики календарного разбора и неизвестного имени реквизита зависит от Java.

## Общие ошибки HTTP

Примеры относятся к Java-сервису. Для первых четырёх строк таблицы используйте команду из раздела
[ошибок входных данных](#ошибки-входных-данных) с указанным путём и телом.
Для GET достаточно `curl -sS -i -H 'Accept: application/json' "$BASE_URL/api/no-such-route"`.

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| POST `/api/format/` с телом `{` вместо полного JSON. Пустое тело и два объекта подряд дают тот же ответ | 400 | `{"detail": "Ожидается корректный JSON."}` |
| GET `/api/no-such-route` | 404 | `{"detail": "Адрес не найден."}` |
| POST `/api/health` с телом `{}` | 405 | `{"detail": "Метод запроса не поддерживается."}` |
| POST `/api/format/` с телом `{}` и `Content-Type: text/plain` | 415 | `{"detail": "Используйте Content-Type: application/json."}` |
| Тело запроса к `/api/` превышает 32768 байтов | 413 | `{"detail": "Размер запроса не должен превышать 32 КиБ."}` |
| Превышен лимит запросов к `/api/` или лимит импорта | 429 | `{"detail": "Слишком много запросов. Подождите минуту и попробуйте снова."}` |
| Необработанный сбой приложения. Пример с [пользовательской схемой](#пользовательская-схема) | 500 | `{"detail": "Внутренняя ошибка сервера. Повторите запрос позже."}` |

### HTTP 406 при несовместимом Accept

В первом запросе Java вернула пустое тело без `Content-Type`. Во втором получена
страница HTML с `Content-Type: text/html;charset=UTF-8`. Дата на странице меняется.

```bash
curl -sS -i -H 'Accept: text/plain' "$BASE_URL/api/health"
curl -sS -i -H 'Accept: text/html' -H 'Content-Type: application/json' \
  --data-binary '{"profile":"GOST705","fields":{},"context":{}}' "$BASE_URL/api/format-profile"
```

```html
<html><body><h1>Whitelabel Error Page</h1><p>This application has no explicit mapping for /error, so you are seeing this as a fallback.</p><div id='created'>Sun Dec 20 13:19:31 GST 2026</div><div>There was an unexpected error (type=Not Acceptable, status=406).</div></body></html>
```

### Ограничения размера и частоты

На выделенном тестовом экземпляре отправьте 32769 байтов. При свободном лимите частоты
Java вернёт HTTP 413. Если частота уже превышена, первым сработает HTTP 429.

```bash
python3 -c 'print("x"*32769, end="")' |
  curl -sS -i -H 'Accept: application/json' -H 'Content-Type: application/json' \
    --data-binary @- "$BASE_URL/api/format/"
```

При прямом доступе к Java с одного IP и пустых счётчиках отправьте 121 запрос
к `/api/health` или 21 запрос к `/api/import` с телом `{}` за 60 секунд.
Последний запрос получит HTTP 429.
Для проверки каждого лимита используйте отдельное окно. Заголовок `Retry-After: 60`
задаёт паузу в секундах перед повтором. В Compose Nginx может первым вернуть HTTP 413
или 429 с HTML и без `Retry-After`. Для проверки обоих уровней используйте
[сценарий проверки Compose](../scripts/check-compose-http.sh).

## Ответы при специальных условиях

### Доступность правил

На отдельном стенде без активной записи правил получены следующие ответы. Для проверки
импорта клиент каталога подменён локальной заглушкой, которая вернула книгу. Сервис
сначала получает метаданные, затем запрашивает правила оформления.

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| GET /api/health/ | 503 | `{"status": "not_ready"}` |
| GET /api/schema | 503 | `{"detail": "Правила оформления ещё не загружены. Обратитесь к администратору."}` |
| POST /api/format с телом `{"source_type": "book", "fields": {"authors": "Иванов И. И.", "title": "Название", "city": "Самара", "publisher": "Издательство", "year": "2026"}}` | 503 | `{"detail": "Правила оформления ещё не загружены. Обратитесь к администратору."}` |
| POST /api/import с телом `{"identifier": "10.5555/local-stub"}` | 503 | `{"detail": "Правила оформления ещё не загружены. Обратитесь к администратору."}` |

При другом сбое чтения правил обработчик `GET /api/health/` возвращает HTTP 503
с телом `{"status":"unavailable"}`. Для `/api/schema/`, `/api/format/` и `/api/import/`
необработанный сбой чтения даёт HTTP 500 с общим сообщением из таблицы выше.
Эти варианты приведены по коду обработчиков.

### Пользовательская схема

На отдельном стенде в шаблон книги добавили необязательные текстовые поля
`pageMeaning`, `author` и `arbitrary`. Пример запроса к `POST /api/format` с допустимым
для схемы полем и недопустимой ролью страниц в модели источника

```json
{
  "source_type": "book",
  "fields": {
    "authors": "Иванов И. И.",
    "title": "Пример",
    "city": "Самара",
    "publisher": "Наука",
    "year": "2024",
    "pageMeaning": "invalid"
  }
}
```

Получен HTTP 500 с телом `{"detail":"Внутренняя ошибка сервера. Повторите запрос позже."}`.
Тот же ответ получен при конфликте непустых `author` и `authors` и при заполнении
неизвестного модели поля `arbitrary`. С начальной схемой эти дополнительные поля
попадают в список неизвестных ключей и дают HTTP 400.

### Имитация ответов каталогов

В следующих запросах `POST /api/import` локальная заглушка подменяла клиент метаданных.
Для повторения на тестовом стенде верните из клиента указанный JSON для соответствующего
идентификатора. Внешние сервисы в этих сценариях не вызывались.

| Запрос или условие | HTTP | Тело ответа |
| --- | --- | --- |
| `{"identifier":"9780140328721"}` и пустой объект Open Library `{}` | 404 | `{"detail": "Не удалось найти источник. Проверьте идентификатор."}` |
| `{"identifier":"10.5555/unsupported"}` и ответ Crossref `{"message":{"type":"dataset"}}` | 422 | `{"detail": "Тип этой публикации пока не поддерживается автоматическим импортом. Используйте ручную форму."}` |
| `{"identifier":"10.5555/malformed"}` и ответ Crossref `{}` без `message` | 502 | `{"detail": "Источник данных вернул некорректный ответ."}` |

### Ошибки связи с каталогами

Для этих сценариев указаны ответы `POST /api/import` по обработчикам Java.
Проверки клиента с локальным HTTP-сервером находятся в
[MetadataClientTest.java](../backend/src/test/java/ru/ssau/bibliography/MetadataClientTest.java).
Для воспроизведения на уровне клиента задайте тестовому серверу соответствующий
статус или тело ответа. Конкретный DOI или ISBN сам по себе не гарантирует ошибку.

| Условие у провайдера | HTTP сервиса | Тело ответа сервиса |
| --- | --- | --- |
| HTTP 404 | 404 | `{"detail":"Не удалось найти источник. Проверьте идентификатор."}` |
| HTTP 3xx | 502 | `{"detail":"Источник данных вернул неожиданный ответ. Попробуйте позже."}` |
| Успешный ответ с JSON-массивом вместо объекта или неверный тип записи ISBN | 502 | `{"detail":"Источник данных вернул некорректный ответ."}` |
| HTTP 429 | 503 | `{"detail":"Источник данных временно ограничил запросы. Попробуйте позже."}` |
| Тайм-аут, сетевой сбой, превышение размера ответа, ошибка чтения или разбора JSON, другой неуспешный HTTP-статус | 503 | `{"detail":"Источник данных недоступен. Повторите запрос позже или заполните поля вручную."}` |

## Происхождение примеров

В ходе W04 тестировщик проверил ошибки входных данных из таблиц, ограничения, неполный
краткий профиль, отсутствие правил и ответы заглушки каталогов. Ревьюер на том же JAR
проверил HTTP 406 и ошибки пользовательской схемы. Обе проверки прошли на версии
`280f6490e8b481d52ba37e990865068f2bc0a32c`. В коммите `79b96678` опубликовано описание API.

У версий `280f6490`, `79b96678` и `2926d58` совпадает идентификатор дерева `backend`
`174e4f98ac9f73c6285193c77dd21e1a414c066c`. Примеры для неверного года, невозможной
даты, сбоя чтения правил и ошибок связи с каталогами составлены по коду обработчиков.
