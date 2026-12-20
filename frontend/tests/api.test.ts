import { test } from "node:test";
import assert from "node:assert/strict";
import { api, ApiError, defaultSourceType, hasImportTemplate } from "../src/api.ts";

const article = {
  label: "Статья", fields: [{ name: "title", type: "text", required: true }],
};
const schema = {
  id: "gost-7-0-5-2008", label: "ГОСТ", version: "1.0.0",
  types: { "journal-article": article },
};
const imported = {
  title: "Глава", source_type: "book-chapter", template_type: "collection-article",
  fields: { title: "Глава" }, provider: "Crossref",
  source_url: "https://doi.org/10.1234/chapter", identifier: "10.1234/chapter",
  formatted: null, errors: { title: "Исправьте название" },
  warnings: ["Проверьте сведения."],
};

function json(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), { status });
}

test("malformed schema responses reject, a valid response permits retry", async (t) => {
  const fetch = t.mock.method(globalThis, "fetch", async () => new Response("<html>error</html>"));
  await assert.rejects(api("schema"), ApiError);
  fetch.mock.mockImplementation(async () => json(null));
  await assert.rejects(api("schema"), ApiError);
  fetch.mock.mockImplementation(async () => json({}));
  await assert.rejects(api("schema"), ApiError);
  fetch.mock.mockImplementation(async () => json({ ...schema, types: {} }));
  await assert.rejects(api("schema"), ApiError);
  fetch.mock.mockImplementation(async () => json({ ...schema, types: { book: { fields: null } } }));
  await assert.rejects(api("schema"), ApiError);
  fetch.mock.mockImplementation(async () => json(schema));
  assert.equal(defaultSourceType(await api("schema")), "journal-article");
  fetch.mock.mockImplementation(async () => json({ ...schema, types: { ...schema.types, book: article } }));
  assert.equal(defaultSourceType(await api("schema")), "book");
});

test("schema accepts omitted optional labels and flags", async (t) => {
  t.mock.method(globalThis, "fetch", async () => json({
    ...schema, types: { book: { fields: [{ name: "title", type: "text" }] } },
  }));
  const result = await api("schema");
  assert.equal(result.types.book.label, "book");
  assert.equal(result.types.book.fields[0].label, "title");
  assert.equal(result.types.book.fields[0].required, false);
});

test("numeric required flags defer to the server while booleans and strings are respected", async (t) => {
  // JSON numbers 1 and 1.0 are indistinguishable after parsing in JavaScript.
  const flags = ["0.5", "1.0", "2", "0", "true", "false", '"true"', '" true "', '"false"'];
  const fields = flags.map((flag, index) =>
    `{"name":"field${index}","type":"text","required":${flag}}`);
  t.mock.method(globalThis, "fetch", async () => new Response(
    `{"id":"gost-7-0-5-2008","label":"ГОСТ","version":"1.0.0","types":{"book":{"fields":[${fields.join(",")}]}}}`,
  ));
  const result = await api("schema");
  assert.deepEqual(result.types.book.fields.map((field) => field.required),
    [false, false, false, false, true, false, true, true, false]);
});

test("invalid import and format responses reject, incomplete import remains usable", async (t) => {
  const fetch = t.mock.method(globalThis, "fetch", async () => json({}));
  await assert.rejects(api("import", { identifier: "invalid!" }), ApiError);
  await assert.rejects(api("format", {}), ApiError);
  fetch.mock.mockImplementation(async () => json({ source_type: "book", formatted: null }));
  await assert.rejects(api("format", {}), ApiError);
  fetch.mock.mockImplementation(async () => json({ ...imported, warnings: null }));
  await assert.rejects(api("import", {}), ApiError);
  fetch.mock.mockImplementation(async () => json({ ...imported, source_url: "javascript:alert(1)" }));
  await assert.rejects(api("import", {}), ApiError);
  fetch.mock.mockImplementation(async () => json(imported));
  const result = await api("import", { identifier: imported.identifier });
  assert.deepEqual(result, imported);
  assert.equal(hasImportTemplate(schema, result), false);
  assert.equal(hasImportTemplate({ ...schema, types: { "collection-article": article } }, result), true);
  assert.equal(hasImportTemplate({ ...schema, types: { "journal-article": article } },
    { ...result, template_type: "journal-article" }), false);
  fetch.mock.mockImplementation(async () => json({ source_type: "book", formatted: "Готовая ссылка" }));
  assert.equal((await api("format", {})).formatted, "Готовая ссылка");
});

test("HTTP errors and cancellation retain the original handling", async (t) => {
  const fetch = t.mock.method(globalThis, "fetch", async () => json({ fields: { title: ["Ошибка"] } }, 400));
  await assert.rejects(api("format", {}), (error: ApiError) => error.fields.title === "Ошибка");
  fetch.mock.mockImplementation(async () => new Response("<html>limited</html>", { status: 429 }));
  await assert.rejects(api("import", {}), /Слишком много запросов/);
  const controller = new AbortController();
  const aborted = new DOMException("Aborted", "AbortError");
  fetch.mock.mockImplementation(async () => { throw aborted; });
  controller.abort();
  await assert.rejects(api("schema", undefined, controller.signal), (error) => error === aborted);
});
