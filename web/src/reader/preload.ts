import { Book, RemoteFile, contentURL } from "../model";

type IdleWindow = Window & {
  requestIdleCallback?: (callback: () => void, options?: { timeout: number }) => number;
  cancelIdleCallback?: (handle: number) => void;
};

export function warmBookIndex(book: Book) {
  if (!(book.format === "epub" || book.format === "mobi" || book.format === "azw3")) return () => undefined;
  let cancelled = false;
  const idleWindow = window as IdleWindow;
  const start = () => {
    if (cancelled) return;
    void import("foliate-js/view.js").then(async ({ makeBook }) => {
      if (cancelled) return;
      const parsed = await makeBook(new RemoteFile(contentURL(book), `${book.title}.${book.format}`, book.size, bookMIME(book.format), book.modified));
      if (cancelled) {
        parsed.destroy?.();
        return;
      }
      parsed.destroy?.();
    }).catch(() => undefined);
  };
  const idleID = idleWindow.requestIdleCallback?.(start, { timeout: 1500 });
  const timer = idleID === undefined ? window.setTimeout(start, 700) : 0;
  return () => {
    cancelled = true;
    if (idleID !== undefined) idleWindow.cancelIdleCallback?.(idleID);
    if (timer) window.clearTimeout(timer);
  };
}

function bookMIME(format: Book["format"]) {
  if (format === "epub") return "application/epub+zip";
  if (format === "mobi") return "application/x-mobipocket-ebook";
  return "application/vnd.amazon.ebook";
}
