export type ServerInfo = {
  name: string;
  version: string;
  api_version: number;
  auth_required: boolean;
  formats: string[];
};

export type Book = {
  id: string;
  title: string;
  file_name: string;
  author?: string;
  format: "epub" | "mobi" | "azw3" | "pdf" | "cbz" | "txt";
  shelf: string;
  shelf_kind: "book" | "comic";
  category?: string;
  series?: string;
  is_comic: boolean;
  fixed_layout?: boolean;
  page_direction?: "ltr" | "rtl";
  size: number;
  modified: string;
  progress: number;
  locator?: string;
  progress_time?: string;
  favorite: boolean;
  tags?: string[];
  reading_seconds?: number;
  cover_url?: string;
};

export type ComicPage = { index: number; name: string; url: string };
export type ServerFont = { name: string; url: string; size: number };

export type Bookshelf = { name: string; path: string; kind: "auto" | "book" | "comic" };

export type ReadingStats = {
  total_seconds: number;
  today_seconds: number;
  days: { date: string; seconds: number }[] | null;
  books: { book_id: string; title?: string; seconds: number }[] | null;
};

export type ScanStatus = {
  status: "idle" | "running" | "success" | "error";
  started_at?: string;
  finished_at?: string;
  count: number;
  elapsed_ms: number;
  error?: string;
};

export type BookPage = {
  books: Book[];
  count: number;
  total?: number;
  page?: number;
  page_size?: number;
};

export type AnnotationKind = "bookmark" | "highlight" | "note";

export type Annotation = {
  id: string;
  book_id: string;
  kind: AnnotationKind;
  locator: string;
  text?: string;
  note?: string;
  color?: string;
  created_at: string;
  updated_at: string;
};

const deviceStorageKey = "lumos-device-id";

function deviceID() {
  try {
    const stored = localStorage.getItem(deviceStorageKey);
    if (stored) return stored;
    const generated = typeof crypto.randomUUID === "function"
      ? crypto.randomUUID()
      : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
    localStorage.setItem(deviceStorageKey, generated);
    return generated;
  } catch {
    return "web-session";
  }
}

export async function api<T>(path: string, init?: RequestInit): Promise<T> {
  const jsonBody = init?.body && !(init.body instanceof FormData);
  const headers = new Headers(init?.headers);
  headers.set("X-Lumos-Device-ID", deviceID());
  if (jsonBody) headers.set("Content-Type", "application/json");
  const response = await fetch(path, {
    credentials: "same-origin",
    ...init,
    headers,
  });
  if (response.status === 401) window.dispatchEvent(new Event("lumos:unauthorized"));
  if (!response.ok) {
    const body = await response.json().catch(() => ({ error: "请求失败" }));
    throw new Error(body.error ?? "请求失败");
  }
  return response.status === 204 ? (undefined as T) : response.json();
}

class RemoteSlice {
  constructor(
    private readonly file: RemoteFile,
    private readonly start: number,
    readonly size: number,
    readonly type: string,
  ) {}

  async arrayBuffer() {
    return this.file.readRange(this.start, this.size);
  }

  async text() {
    return new TextDecoder().decode(await this.arrayBuffer());
  }
}

const remoteBlockSize = 512 * 1024;
const remoteBlockLimit = 32;
const remoteFileCacheLimit = 4;
const remoteBlockCaches = new Map<string, Map<number, Promise<ArrayBuffer>>>();

function touchRemoteCache(cacheKey: string, cache: Map<number, Promise<ArrayBuffer>>) {
  remoteBlockCaches.delete(cacheKey);
  remoteBlockCaches.set(cacheKey, cache);
  while (remoteBlockCaches.size > remoteFileCacheLimit) {
    const oldest = remoteBlockCaches.keys().next().value;
    if (oldest === undefined) break;
    remoteBlockCaches.delete(oldest);
  }
}

async function fetchRemoteRange(url: string, start: number, size: number) {
  const response = await fetch(url, {
    credentials: "same-origin",
    headers: { Range: `bytes=${start}-${start + size - 1}` },
  });
  if (response.status === 401) window.dispatchEvent(new Event("lumos:unauthorized"));
  if (response.status !== 206 && !response.ok) throw new Error(`读取书籍失败：${response.status}`);
  const buffer = await response.arrayBuffer();
  return response.status === 206 ? buffer : buffer.slice(start, start + size);
}

// File-compatible ranges let foliate-js read archives and Kindle files without downloading them whole.
export class RemoteFile {
  readonly lastModified: number;

  constructor(
    readonly url: string,
    readonly name: string,
    readonly size: number,
    readonly type: string,
    readonly revision = "",
  ) {
    const parsed = Date.parse(revision);
    this.lastModified = Number.isFinite(parsed) ? parsed : Date.now();
  }

  slice(start = 0, end = this.size, type = this.type) {
    const from = Math.max(0, Math.min(this.size, start < 0 ? this.size + start : start));
    const to = Math.max(from, Math.min(this.size, end < 0 ? this.size + end : end));
    return new RemoteSlice(this, from, to - from, type);
  }

  arrayBuffer() {
    return this.slice().arrayBuffer();
  }

  async readRange(start: number, size: number) {
    const from = Math.max(0, Math.min(this.size, start));
    const length = Math.max(0, Math.min(size, this.size - from));
    if (!length) return new ArrayBuffer(0);
    if (from === 0 && length === this.size) return fetchRemoteRange(this.url, from, length);

    const first = Math.floor(from / remoteBlockSize) * remoteBlockSize;
    const last = Math.floor((from + length - 1) / remoteBlockSize) * remoteBlockSize;
    const cacheKey = `${this.url}:${this.size}:${this.revision}`;
    let cache = remoteBlockCaches.get(cacheKey);
    if (!cache) {
      cache = new Map();
      touchRemoteCache(cacheKey, cache);
    } else {
      touchRemoteCache(cacheKey, cache);
    }
    const blocks: Promise<ArrayBuffer>[] = [];
    for (let offset = first; offset <= last; offset += remoteBlockSize) {
      let block = cache.get(offset);
      if (!block) {
        if (cache.size >= remoteBlockLimit) {
          const oldest = cache.keys().next().value;
          if (oldest !== undefined) cache.delete(oldest);
        }
        block = fetchRemoteRange(this.url, offset, Math.min(remoteBlockSize, this.size - offset));
        cache.set(offset, block);
      block.catch(() => {
        if (cache?.get(offset) === block) cache.delete(offset);
        if (!cache?.size && remoteBlockCaches.get(cacheKey) === cache) remoteBlockCaches.delete(cacheKey);
      });
      } else {
        cache.delete(offset);
        cache.set(offset, block);
      }
      blocks.push(block);
    }
    const result = new Uint8Array(length);
    const loaded = await Promise.all(blocks);
    let target = 0;
    for (let index = 0; index < loaded.length; index++) {
      const sourceStart = index === 0 ? from - first : 0;
      const count = Math.min(loaded[index].byteLength - sourceStart, length - target);
      result.set(new Uint8Array(loaded[index], sourceStart, count), target);
      target += count;
    }
    return result.buffer;
  }
}

export function contentURL(book: Book) {
  return `/api/books/${book.id}/content`;
}

export function fileStem(name: string) {
  return name.replace(/\.[^./]+$/, "");
}

export function saveProgress(bookID: string, position: number, locator: string, keepalive = false) {
  return api(`/api/books/${bookID}/progress`, {
    method: "PUT",
    body: JSON.stringify({ position: Math.max(0, Math.min(1, position)), locator }),
    keepalive,
  });
}

export async function loadAnnotations(bookID: string) {
  const result = await api<{ annotations?: Annotation[] | null }>(`/api/books/${encodeURIComponent(bookID)}/annotations`);
  return { annotations: Array.isArray(result.annotations) ? result.annotations : [] };
}

export function saveAnnotation(bookID: string, input: Pick<Annotation, "kind" | "locator" | "text" | "note" | "color">) {
  return api<Annotation>(`/api/books/${encodeURIComponent(bookID)}/annotations`, {
    method: "POST",
    body: JSON.stringify(input),
  });
}

export function updateAnnotation(bookID: string, annotationID: string, input: Pick<Annotation, "kind" | "locator" | "text" | "note" | "color">) {
  return api<Annotation>(`/api/books/${encodeURIComponent(bookID)}/annotations/${encodeURIComponent(annotationID)}`, {
    method: "PUT",
    body: JSON.stringify(input),
  });
}

export function deleteAnnotation(bookID: string, annotationID: string) {
  return api<void>(`/api/books/${encodeURIComponent(bookID)}/annotations/${encodeURIComponent(annotationID)}`, { method: "DELETE" });
}

export function addReadingTime(bookID: string, seconds: number) {
  return api(`/api/books/${bookID}/reading-time`, {
    method: "POST",
    body: JSON.stringify({ seconds }),
    keepalive: true,
  });
}
