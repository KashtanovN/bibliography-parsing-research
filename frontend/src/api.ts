export type Field = {
  name: string;
  label: string;
  type: string;
  required: boolean;
  hint?: string;
  options?: string[];
};
export type SourceConfig = { label: string; fields: Field[] };
export type Schema = {
  id: string;
  label: string;
  version: string;
  types: Record<string, SourceConfig>;
};
export type Values = Record<string, string>;
export type Errors = Record<string, string>;
export type Imported = {
  title: string | null;
  source_type: string;
  template_type?: string;
  fields: Values;
  provider: string;
  source_url: string;
  identifier: string;
  formatted: string | null;
  errors: Errors;
  warnings: string[];
};
export type Formatted = { source_type: string; formatted: string };
export class ApiError extends Error {
  readonly fields: Errors;

  constructor(message: string, fields: Errors = {}) {
    super(message);
    this.fields = fields;
  }
}
function object(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function textMap(value: unknown): value is Values {
  return object(value) && Object.values(value).every((item) => typeof item === "string");
}

function stringList(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((item) => typeof item === "string");
}

function httpUrl(value: unknown): value is string {
  if (typeof value !== "string") return false;
  try {
    const url = new URL(value);
    return url.protocol === "http:" || url.protocol === "https:";
  } catch {
    return false;
  }
}

function invalidResponse(): never {
  throw new ApiError("Сервер вернул некорректный ответ. Повторите запрос позже.");
}

function schemaResponse(value: unknown): Schema {
  if (!object(value) || typeof value.id !== "string" ||
      typeof value.label !== "string" || typeof value.version !== "string" ||
      !object(value.types) || !Object.keys(value.types).length) invalidResponse();

  const types = Object.fromEntries(Object.entries(value.types).map(([id, config]) => {
    if (!object(config) || !Array.isArray(config.fields) || !config.fields.length) invalidResponse();
    const fields: Field[] = config.fields.map((field: unknown) => {
      if (!object(field) || typeof field.name !== "string" || !field.name.trim() ||
          typeof field.type !== "string" ||
          !["text", "number", "date", "url", "select"].includes(field.type) ||
          (field.type === "select" && !Array.isArray(field.options))) invalidResponse();
      // Custom schemas may omit UI metadata. JSON.parse loses the distinction between
      // numeric forms such as 1 and 1.0, so the server checks numeric required flags.
      return {
        name: field.name,
        type: field.type,
        label: typeof field.label === "string" ? field.label : field.name,
        required: field.required === true ||
          (typeof field.required === "string" && field.required.trim() === "true"),
        hint: typeof field.hint === "string" ? field.hint : undefined,
        options: Array.isArray(field.options)
          ? field.options.map((option: unknown) => option !== null && typeof option === "object" ? "" : String(option))
          : undefined,
      };
    });
    return [id, { label: typeof config.label === "string" ? config.label : id, fields }];
  }));
  return { id: value.id, label: value.label, version: value.version, types };
}

function importResponse(value: unknown): Imported {
  if (!object(value) || typeof value.source_type !== "string" ||
      (value.template_type !== undefined && typeof value.template_type !== "string") ||
      (value.title !== null && typeof value.title !== "string") ||
      !textMap(value.fields) || !textMap(value.errors) || !stringList(value.warnings) ||
      typeof value.provider !== "string" || !httpUrl(value.source_url) ||
      typeof value.identifier !== "string" ||
      (value.formatted !== null && typeof value.formatted !== "string")) invalidResponse();
  return {
    title: value.title,
    source_type: value.source_type,
    template_type: value.template_type,
    fields: value.fields,
    errors: value.errors,
    warnings: value.warnings,
    provider: value.provider,
    source_url: value.source_url,
    identifier: value.identifier,
    formatted: value.formatted,
  };
}

function formatResponse(value: unknown): Formatted {
  if (!object(value) || typeof value.source_type !== "string" ||
      typeof value.formatted !== "string") invalidResponse();
  return { source_type: value.source_type, formatted: value.formatted };
}

const responses = { schema: schemaResponse, import: importResponse, format: formatResponse };

export async function api<Path extends keyof typeof responses>(
  path: Path,
  body?: unknown,
  signal?: AbortSignal,
): Promise<ReturnType<(typeof responses)[Path]>> {
  const timeout = AbortSignal.timeout(45000);
  let response: Response;
  try {
    response = await fetch(
      `${import.meta.env?.VITE_API_BASE || "/api"}/${path}/`,
      {
        method: body ? "POST" : "GET",
        headers: body ? { "Content-Type": "application/json" } : undefined,
        body: body ? JSON.stringify(body) : undefined,
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      },
    );
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new ApiError(
      "Не удалось связаться с сервером. Проверьте соединение и повторите запрос.",
    );
  }
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const fields =
      data?.fields && typeof data.fields === "object"
        ? Object.fromEntries(
            Object.entries(data.fields).map(([k, v]) => [
              k,
              Array.isArray(v) ? v.join(" ") : String(v),
            ]),
          )
        : {};
    const detail =
      typeof data?.detail === "string"
        ? data.detail
        : response.status === 429
          ? "Слишком много запросов. Подождите минуту и попробуйте снова."
          : Object.keys(fields).length
            ? "Проверьте отмеченные поля."
            : "Не удалось выполнить запрос. Попробуйте позже.";
    throw new ApiError(detail, fields);
  }
  return responses[path](data) as ReturnType<(typeof responses)[Path]>;
}

/** Select the default manual source, even when the active schema has no book template. */
export function defaultSourceType(schema: Schema): string {
  return Object.hasOwn(schema.types, "book") ? "book" : Object.keys(schema.types)[0];
}

export function hasImportTemplate(schema: Schema, imported: Imported): boolean {
  const expected = imported.source_type === "book-chapter" ? "collection-article" : imported.source_type;
  const template = imported.template_type ?? expected;
  return template === expected && Object.hasOwn(schema.types, template);
}
