# Сервер библиографических ссылок

Сервер принимает реквизиты источника или импортирует их по DOI и ISBN. Он проверяет поля и формирует ссылку по выбранным правилам. В PostgreSQL хранится актуальная версия схемы оформления.

[Описание REST API](../docs/API.md) · [Примеры запросов и ответов](../docs/API_EXAMPLES.md) · [Модель источника](../docs/SOURCE_MODEL.md)

## Структура проекта

Пути в этом разделе указаны относительно `backend/`.

| Путь | Назначение |
|---|---|
| [pom.xml](pom.xml), `mvnw`, `mvnw.cmd` | Зависимости, сборка JAR и запуск Maven Wrapper |
| [src/main/java/ru/ssau/bibliography/](src/main/java/ru/ssau/bibliography/) | Пакет `ru.ssau.bibliography` с HTTP-контроллерами, сервисами, моделью источника и доступом к БД |
| [src/main/java/ru/ssau/bibliography/research/](src/main/java/ru/ssau/bibliography/research/) | Пакет `ru.ssau.bibliography.research` с командами исследования, парсерами и оценкой результатов |
| [src/main/resources/](src/main/resources/) | Настройки приложения, SQL-миграции и начальная схема оформления |
| [src/test/java/](src/test/java/), [src/test/python/](src/test/python/) | Модульные и интеграционные тесты Java, проверки сценариев исследования |
| [Dockerfile](Dockerfile) | Сборка JAR и запуск приложения в контейнере Java 17 |

### Обработка запросов

`BibliographyApplication` запускает Spring Boot. При вызове исследовательской команды из того же JAR он передаёт управление соответствующему классу пакета `research`. Например, `ParseReferencesCommand` запускает разбор ссылок, `EvaluateRunCommand` оценивает результаты, а `FormatRunCommand` оформляет источники. Порядок работы описан в [руководстве по эксперименту](../docs/EXPERIMENTS.md).

| Компоненты | Роль в работе сервера |
|---|---|
| `ApiRequestFilter`, `ApiExceptionHandler`, `ApiProblem` | Фильтр ограничивает размер и частоту запросов. Обработчик преобразует ошибки в HTTP-ответы с JSON. |
| `CitationController` | Проверяет готовность, отдаёт активную схему, принимает поля формы и идентификаторы для импорта. |
| `MetadataImporter`, `MetadataClient` | По DOI импортёр обращается к Crossref, по ISBN — к Open Library. Клиент запрашивает и кеширует метаданные. |
| `SourceAdapters`, `BibliographicSource`, `SourceEnvelope` | Адаптеры приводят реквизиты к общей модели. Оболочка связывает источник с данными о его происхождении и диагностикой. |
| `CitationFormattingService`, `CitationFormatter` | Сервис передаёт источник и правила форматтеру. Для формы и импорта форматтер проверяет поля и собирает ссылку по шаблону из базы. |
| `FormattingProfileController`, `SharedCitationFormatter` | Контроллер выдаёт список кратких профилей и принимает данные для оформления. Общий сервис использует для этих профилей `SharedCitationFormatter`. |
| `StandardService`, `StandardRepository`, `CitationStandard` | Сервис загружает начальные правила и читает активную запись через репозиторий. Сущность хранит ключ, версию и схему в формате JSONB. |

При запуске Flyway применяет [миграцию](src/main/resources/db/migration/V1__citation_standards.sql) для таблицы `bibliography_citationstandard`, затем Hibernate проверяет её структуру. Если записи `gost-7-0-5-2008` ещё нет, `StandardService` проверяет и сохраняет правила из [gost705.json](src/main/resources/gost705.json). При повторном запуске сервис использует сохранённую запись.

## Зависимости и настройки

Сервер использует Java 17, Spring Boot 3.5.16, встроенный Tomcat и PostgreSQL 17. Maven загружает Spring Web, Spring Data JPA с Hibernate, драйвер PostgreSQL, Flyway, Caffeine для кеширования и jsoup для обработки данных импорта. Исследовательский код использует Apache POI для чтения Excel. Для импорта нужен исходящий HTTPS к `api.crossref.org` и `openlibrary.org`.

Переменные окружения для отдельного Java-процесса определены в [application.yml](src/main/resources/application.yml).

| Переменная | Значение по умолчанию и назначение |
|---|---|
| `POSTGRES_HOST`, `POSTGRES_PORT` | `localhost`, `5432` для подключения к PostgreSQL |
| `POSTGRES_DB`, `POSTGRES_USER` | `bibliography` для базы и роли |
| `POSTGRES_PASSWORD` | Пустая строка. Для подключения с паролем задайте пароль роли. |
| `DATABASE_URL` | При наличии заменяет составной JDBC URL целиком. Пример адреса — `jdbc:postgresql://localhost:5432/bibliography`. |
| `SERVER_ADDRESS`, `SERVER_PORT` | `127.0.0.1`, `8000` для HTTP-сервера |
| `CROSSREF_MAILTO` | Необязательный адрес технического контакта для Crossref |
| `TRUST_PROXY_HEADERS` | `false` при прямом подключении. Значение `true` включает доверие к `X-Real-IP` от прокси. |

## Отдельный запуск Java

Для команд ниже нужны JDK 17, Bash, `curl`, работающий PostgreSQL 17 и его клиентские утилиты. При первой сборке Maven Wrapper скачивает Maven 3.9.11 и зависимости. Начните в корне репозитория.

### Подготовка пустой базы

Пример рассчитан на локальный PostgreSQL на порту 5432 с парольной аутентификацией по TCP. В терминале администратора PostgreSQL создайте новую роль и базу с этой ролью в качестве владельца. Если имя администратора отличается от имени пользователя системы, предварительно задайте `PGUSER` с именем роли администратора. Для подключения утилит по TCP задайте `PGHOST=localhost` и `PGPORT=5432` в окружении этого терминала.

```bash
createuser --no-superuser --no-createdb --no-createrole --pwprompt bibliography
createdb --owner=bibliography bibliography
```

Введите новый пароль роли дважды по запросу `createuser`. Для существующей пустой базы используйте её имя и роль владельца в настройках ниже. Роли нужны права на создание таблиц в схеме `public`.

### Сборка и запуск

В обычном терминале из корня репозитория перейдите в `backend/`. Команды используют локальный адрес и порт по умолчанию. Если в окружении задан `DATABASE_URL`, проверьте, что он указывает на подготовленную базу. Введите пароль роли при запросе в терминале.

```bash
cd backend
./mvnw -Dmaven.test.skip=true package
export POSTGRES_HOST=localhost POSTGRES_PORT=5432
export POSTGRES_DB=bibliography POSTGRES_USER=bibliography
read -rs -p 'Пароль роли PostgreSQL: ' POSTGRES_PASSWORD
printf '\n'
export POSTGRES_PASSWORD
java -jar target/bibliography-1.0.0.jar
```

В другом терминале проверьте готовность сервера.

```bash
curl --fail http://127.0.0.1:8000/api/health/
```

Для остановки нажмите `Ctrl+C` в терминале с Java. База остаётся доступной для следующего запуска.

## Запуск в Docker Compose

Установите Docker Engine с Docker Compose v2 или Docker Desktop. Для проверки нужен `curl`. Все команды выполняйте из корня репозитория.

При первом запуске создайте `.env` из [шаблона](../.env.example). Если файл уже есть, переходите к настройкам.

```bash
cp -n .env.example .env
```

В `.env` задайте непустой `POSTGRES_PASSWORD` для новой базы. Случайное значение можно получить командой `openssl rand -hex 32`. Для существующего тома используйте пароль, заданный при его создании. В `APP_PORT` укажите свободный порт хоста, по умолчанию `8080`. При необходимости заполните `CROSSREF_MAILTO`. Значения одноимённых переменных окружения оболочки имеют приоритет над `.env`.

```bash
docker compose up --build -d --wait --wait-timeout 180
docker compose ps
curl --fail http://127.0.0.1:8080/api/health/
```

В [compose.yaml](../compose.yaml) сервис `db` запускает PostgreSQL, а `backend` после готовности базы подключается к `db:5432`. Java слушает `0.0.0.0:8000` внутри сети Compose. После проверки готовности бэкенда запускается `frontend` с Nginx. На хосте доступен только порт Nginx на `127.0.0.1`. Nginx передаёт запросы `/api/` в Java и устанавливает `X-Real-IP`, поэтому в контейнере включён `TRUST_PROXY_HEADERS=true`.

Если меняли `APP_PORT`, подставьте его в адрес проверки. Для остановки из корня выполните `docker compose down`. Данные PostgreSQL сохраняются в томе `postgres_data`.

## Проверка готовности и первый запрос

В обоих вариантах `GET /api/health/` возвращает HTTP 200 и `{"status":"ok"}`, когда сервер может прочитать активную схему. При HTTP 503 со статусом `not_ready` дождитесь загрузки правил и повторите запрос. При `unavailable` проверьте подключение к PostgreSQL и журнал Java. В Compose журнал доступен по команде `docker compose logs backend` из корня.

Для [примеров API](../docs/API_EXAMPLES.md) задайте в терминале с `curl` адрес запущенного сервера. Для отдельного Java-процесса выполните

```bash
BASE_URL=http://127.0.0.1:8000
```

Для Compose с настройками по умолчанию выполните

```bash
BASE_URL=http://127.0.0.1:8080
```

В том же терминале запросите шаблоны оформления.

```bash
curl --fail "$BASE_URL/api/schema/"
```

В начальной схеме поле `id` равно `gost-7-0-5-2008`, а `types` содержит восемь шаблонов. Описание полей, кодов ответа и ошибок приведено в [контракте API](../docs/API.md). Обновление правил и резервное копирование описаны в [руководстве по развёртыванию](../docs/DEPLOYMENT.md).
