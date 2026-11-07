/** Canonical source codes shared by the internal subject and HTTP responses. */
export type SourceType =
  | "book" | "book-chapter" | "journal-article" | "newspaper-article"
  | "collection-article" | "thesis" | "abstract" | "patent"
  | "regulation" | "standard" | "internet-resource";
export type SourceFields = {
  authors?: string; authorFull?: string; title?: string; containerTitle?: string;
  year?: string; volume?: string; issue?: string;
  pages?: string; pageMeaning?: "extent" | "locator"; articleNumber?: string;
  city?: string; publisher?: string; edition?: string;
  isbn?: string; doi?: string; edn?: string; url?: string; accessDate?: string;
  degree?: string; specialtyCode?: string;
  country?: string; patentNumber?: string; publishDate?: string;
  regulationType?: string; approvalDate?: string; number?: string;
};
export type BibliographicSource = {
  modelVersion: "citation-source-v1";
  sourceType?: SourceType;
  fields: SourceFields;
};
