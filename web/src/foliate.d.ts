declare module "foliate-js/view.js" {
  export function makeBook(file: unknown): Promise<{
    getCover?: () => Promise<Blob | null>;
    dir?: "ltr" | "rtl";
    destroy?: () => void;
  }>;
}

interface FoliateRenderer extends HTMLElement {
  setStyles?: (styles: string) => void;
}

interface FoliateTOCItem {
  label?: string;
  href?: string;
  subitems?: FoliateTOCItem[];
}

interface FoliateSection {
  load?: () => Promise<unknown>;
  unload?: () => void;
}

interface FoliateViewElement extends HTMLElement {
  renderer?: FoliateRenderer;
  book?: { toc?: FoliateTOCItem[]; sections?: FoliateSection[] };
  open: (book: unknown) => Promise<void>;
  init: (options: { lastLocation?: unknown; showTextStart?: boolean }) => Promise<void>;
  prev: () => Promise<void>;
  next: () => Promise<void>;
  goLeft: () => Promise<void>;
  goRight: () => Promise<void>;
  goTo: (target: unknown) => Promise<unknown>;
  goToFraction: (fraction: number) => Promise<void>;
  getCFI: (index: number, range?: Range) => string;
  addAnnotation: (annotation: { value: string; color?: string; note?: string }) => Promise<unknown>;
  deleteAnnotation: (annotation: { value: string }) => Promise<unknown>;
  showAnnotation: (annotation: { value: string }) => Promise<unknown>;
  close: () => void;
}

declare module "foliate-js/overlayer.js" {
  export const Overlayer: {
    highlight: (rects: unknown[], options?: { color?: string }) => SVGElement;
  };
}
