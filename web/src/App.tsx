import {
  BookOpen,
  ChevronDown,
  ChevronRight,
  Clock3,
  Folder,
  Grid2X2,
  Info,
  Library,
  LoaderCircle,
  List,
  LogIn,
  PanelsTopLeft,
  RefreshCw,
  Search,
  Sparkles,
  Star,
  Tag,
  X,
} from "lucide-react";
import { CSSProperties, FormEvent, MouseEvent, Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { AccountMenu, AccountPanel, UserPanel } from "./AccountPanels";
import { BookCover } from "./Cover";
import { Book, ServerInfo, api, fileStem } from "./model";
import { warmBookIndex } from "./reader/preload";
import { applyAppTheme, loadAppTheme } from "./theme";

const Reader = lazy(async () => ({ default: (await import("./Reader")).Reader }));

type Section =
  | { kind: "all" }
  | { kind: "recent" }
  | { kind: "collection"; shelfKind: Book["shelf_kind"] }
  | { kind: "shelf"; shelfKind: Book["shelf_kind"]; shelf: string; category?: string };
type SortMode = "recent" | "title" | "progress" | "size";
type ViewMode = "grid" | "list";
function App() {
  const [theme, setTheme] = useState(loadAppTheme);
  const [server, setServer] = useState<ServerInfo>();
  const [authenticated, setAuthenticated] = useState(false);
  const [books, setBooks] = useState<Book[]>([]);
  const [query, setQuery] = useState("");
  const [section, setSection] = useState<Section>({ kind: "all" });
  const [reading, setReading] = useState<Book>();
  const [seriesOpen, setSeriesOpen] = useState<Book[]>();
  const [details, setDetails] = useState<Book>();
  const [panel, setPanel] = useState<AccountPanel>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [sortMode, setSortMode] = useState<SortMode>("recent");
  const [formatFilter, setFormatFilter] = useState<Book["format"] | "all">("all");
  const [favoriteOnly, setFavoriteOnly] = useState(false);
  const [tagFilter, setTagFilter] = useState("all");
  const [viewMode, setViewMode] = useState<ViewMode>("grid");
  const recent = useMemo(() => books
    .filter((book) => book.progress_time)
    .sort((a, b) => (b.progress_time ?? "").localeCompare(a.progress_time ?? "")), [books]);
  const seriesLookup = useMemo(() => {
    const lookup = new Map<string, Book[]>();
    for (const book of books) {
      if (book.shelf_kind !== "comic" || !book.series) continue;
      const key = seriesKey(book);
      const group = lookup.get(key);
      if (group) group.push(book);
      else lookup.set(key, [book]);
    }
    return lookup;
  }, [books]);

  useEffect(() => {
    applyAppTheme(theme);
    localStorage.setItem("lumos-app-theme", JSON.stringify(theme));
  }, [theme]);

  useEffect(() => {
    const target = recent.find((book) => ["epub", "mobi", "azw3"].includes(book.format));
    return target ? warmBookIndex(target) : undefined;
  }, [recent]);

  useEffect(() => {
    const unauthorized = () => {
      setAuthenticated(false);
      setBooks([]);
      setReading(undefined);
      setDetails(undefined);
      setPanel(undefined);
      setError("登录已过期，请重新登录");
    };
    window.addEventListener("lumos:unauthorized", unauthorized);
    return () => window.removeEventListener("lumos:unauthorized", unauthorized);
  }, []);

  const loadBooks = useCallback(async () => {
    const result = await api<{ books: Book[] }>("/api/books");
    setBooks(result.books);
  }, []);

  const logout = useCallback(async () => {
    try {
      await api("/api/session", { method: "DELETE" });
    } catch {
      // The local session is cleared even if the server is already unavailable.
    }
    setAuthenticated(false);
    setBooks([]);
    setReading(undefined);
    setDetails(undefined);
    setPanel(undefined);
  }, []);

  const toggleSeriesFavorite = useCallback(async (seriesBooks: Book[]) => {
    const favorite = !seriesBooks.every((book) => book.favorite);
    setError("");
    try {
      const updated = await Promise.all(seriesBooks.map((book) => api<Book>(`/api/books/${book.id}/metadata`, {
        method: "PUT",
        body: JSON.stringify({ favorite, tags: book.tags ?? [] }),
      })));
      const byID = new Map(updated.map((book) => [book.id, book]));
      setBooks((current) => current.map((book) => byID.get(book.id) ?? book));
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "系列收藏保存失败");
      await loadBooks().catch(() => undefined);
    }
  }, [loadBooks]);

  const toggleBookFavorite = useCallback(async (book: Book) => {
    setError("");
    try {
      const updated = await api<Book>(`/api/books/${book.id}/metadata`, {
        method: "PUT",
        body: JSON.stringify({ favorite: !book.favorite, tags: book.tags ?? [] }),
      });
      setBooks((current) => current.map((item) => item.id === updated.id ? updated : item));
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "收藏保存失败");
      await loadBooks().catch(() => undefined);
    }
  }, [loadBooks]);

  useEffect(() => {
    if (!books.length || reading) return;
    const requested = new URLSearchParams(window.location.search).get("open");
    const book = requested ? books.find((item) => item.id === requested) : undefined;
    if (book) {
      const url = new URL(window.location.href);
      url.searchParams.delete("open");
      window.history.replaceState(null, "", `${url.pathname}${url.search}${url.hash}`);
      setReading(book);
    }
  }, [books, reading]);

  useEffect(() => {
    Promise.all([
      api<ServerInfo>("/api/server"),
      api<{ authenticated: boolean }>("/api/session"),
    ])
      .then(([serverInfo, session]) => {
        setServer(serverInfo);
        setAuthenticated(session.authenticated);
        if (session.authenticated) return loadBooks();
      })
      .catch((reason) => setError(reason.message))
      .finally(() => setLoading(false));
  }, [loadBooks]);

  if (loading) return <Loading />;
  if (!authenticated) {
    return <Login server={server} error={error} onLogin={async (password) => {
      setError("");
      try {
        await api("/api/session", { method: "POST", body: JSON.stringify({ password }) });
        setAuthenticated(true);
        await loadBooks();
      } catch (reason) {
        setError(reason instanceof Error ? reason.message : "登录失败");
      }
    }} />;
  }

  if (reading) {
    const collection = books.filter((book) => book.series && book.series === reading.series && book.shelf === reading.shelf && book.category === reading.category);
    return <Suspense fallback={<Loading />}><Reader book={reading} collection={collection} onBook={setReading} onClose={() => {
      setReading(undefined);
      loadBooks().catch(() => undefined);
    }} /></Suspense>;
  }

  const normalized = query.trim().toLocaleLowerCase();
  const source = section.kind === "recent" ? recent : section.kind === "collection"
    ? books.filter((book) => book.shelf_kind === section.shelfKind)
    : section.kind === "shelf"
    ? books.filter((book) => book.shelf_kind === section.shelfKind && book.shelf === section.shelf && (!section.category || book.category === section.category))
    : books;
  const tagOptions = [...new Set(books.flatMap((book) => book.tags ?? []))].sort((a, b) => a.localeCompare(b, "zh-CN"));
  const visibleBooks = source
    .filter((book) => `${book.title} ${book.author ?? ""} ${book.series ?? ""}`.toLocaleLowerCase().includes(normalized))
    .filter((book) => formatFilter === "all" || book.format === formatFilter)
    .filter((book) => !favoriteOnly || book.favorite)
    .filter((book) => tagFilter === "all" || book.tags?.includes(tagFilter))
    .sort((a, b) => compareBooks(a, b, sortMode));
  const grouped = viewMode === "grid" ? groupSeries(visibleBooks) : { series: [], standalone: visibleBooks };
  const { series, standalone } = grouped;

  return (
    <div className="app-shell">
      <aside className="sidebar">
        <Brand />
        <Navigation books={books} section={section} onChange={setSection} />
        <AccountMenu onOpen={setPanel} onLogout={logout} />
      </aside>

      <main className="main-content">
        <header className="topbar">
          <div className="mobile-brand"><Brand /></div>
          <div className="search-box">
            <Search size={18} />
            <input aria-label="搜索书库" value={query} onChange={(event) => setQuery(event.target.value)} placeholder="搜索书名、作者或系列" />
            {query && <button aria-label="清空搜索" onClick={() => setQuery("")}><X size={16} /></button>}
          </div>
          <button className="button secondary icon-label" onClick={async () => {
            setLoading(true);
            setError("");
            try {
              await api("/api/scan", { method: "POST" });
              await loadBooks();
            } catch (reason) {
              setError(reason instanceof Error ? reason.message : "扫描失败");
            } finally {
              setLoading(false);
            }
          }}><RefreshCw size={16} />重新扫描</button>
          <div className="mobile-account"><AccountMenu onOpen={setPanel} onLogout={logout} /></div>
          <div className="mobile-tabs"><Navigation books={books} section={section} onChange={setSection} compact /></div>
        </header>

        <div key={sectionKey(section)} className="page-view">
          {section.kind === "all" && (
            <section className="hero">
              <div>
                <span className="eyebrow"><Sparkles size={14} /> 你的私人阅读空间</span>
                <h1>把书留在 NAS，<br />把阅读带在身边。</h1>
                <p>无需整本下载，只取此刻要读的章节和页面。</p>
              </div>
              <RecentReads books={recent.slice(0, 3)} onOpen={setReading} />
            </section>
          )}

          <section className={`library-section ${section.kind !== "all" ? "recent-section" : ""}`}>
            <div className="section-heading">
              <div><p>{sectionLabel(section)}</p><h2>{heading(section, normalized, series.length + standalone.length)}</h2></div>
              <span>服务端 v{server?.version}</span>
            </div>
            <div className="library-toolbar" aria-label="书库筛选和排序">
              <label><span>排序</span><select value={sortMode} onChange={(event) => setSortMode(event.target.value as SortMode)}><option value="recent">最近阅读/添加</option><option value="title">标题</option><option value="progress">阅读进度</option><option value="size">文件大小</option></select></label>
              <label><span>格式</span><select value={formatFilter} onChange={(event) => setFormatFilter(event.target.value as Book["format"] | "all")}><option value="all">全部格式</option>{server?.formats.map((format) => <option key={format} value={format}>{format.toUpperCase()}</option>)}</select></label>
              {tagOptions.length > 0 && <label><span>标签</span><select value={tagFilter} onChange={(event) => setTagFilter(event.target.value)}><option value="all">全部标签</option>{tagOptions.map((tag) => <option key={tag} value={tag}>{tag}</option>)}</select></label>}
              <button className={`filter-toggle ${favoriteOnly ? "active" : ""}`} aria-pressed={favoriteOnly} onClick={() => setFavoriteOnly((value) => !value)}><Star size={14} />只看收藏</button>
              <div className="view-toggle" aria-label="视图模式"><button className={viewMode === "grid" ? "active" : ""} aria-label="网格视图" aria-pressed={viewMode === "grid"} onClick={() => setViewMode("grid")}><Grid2X2 size={15} /></button><button className={viewMode === "list" ? "active" : ""} aria-label="列表视图" aria-pressed={viewMode === "list"} onClick={() => setViewMode("list")}><List size={15} /></button></div>
            </div>
            {error && <p className="page-error">{error}</p>}
            {visibleBooks.length ? <div className={`book-grid ${viewMode}`}>
              {series.map((group, index) => <SeriesShelf key={seriesKey(group[0])} books={group} favoriteBooks={seriesLookup.get(seriesKey(group[0])) ?? group} index={index} onOpen={() => setSeriesOpen(seriesLookup.get(seriesKey(group[0])) ?? group)} onFavorite={toggleSeriesFavorite} />)}
              {standalone.map((book, index) => <BookCard key={book.id} book={book} index={series.length + index} onOpen={() => setReading(book)} onDetails={() => setDetails(book)} onFavorite={() => toggleBookFavorite(book)} viewMode={viewMode} />)}
            </div> : (
              <div className="empty-library"><BookOpen size={32} /><h3>{section.kind === "recent" ? "还没有阅读记录" : "这里还没有书"}</h3><p>{section.kind === "recent" ? "打开一本书后，它会出现在这里。" : "检查书架目录后重新扫描。"}</p></div>
            )}
          </section>
        </div>
      </main>

      {panel && <UserPanel kind={panel} server={server} theme={theme} onTheme={setTheme} onClose={() => setPanel(undefined)} onSaved={loadBooks} />}
      {seriesOpen && <VolumePicker books={seriesOpen} onClose={() => setSeriesOpen(undefined)} onOpen={(book) => { setSeriesOpen(undefined); setReading(book); }} />}
      {details && <BookDetails book={details} onClose={() => setDetails(undefined)} onSaved={(book) => { setDetails(book); setBooks((current) => current.map((item) => item.id === book.id ? book : item)); }} />}
    </div>
  );
}

function RecentReads({ books, onOpen }: { books: Book[]; onOpen: (book: Book) => void }) {
  if (!books.length) return <div className="recent-reading empty"><BookOpen size={28} /><strong>从一本书开始</strong><small>阅读进度会在设备间同步</small></div>;
  return <aside className="recent-reading" aria-label="最近阅读">
    <header><div><span>最近阅读</span><strong>接着上次的位置</strong></div><small>滑动查看</small></header>
    <div className="recent-reading-scroll">
      {books.map((book, index) => <button key={book.id} className="recent-reading-card" onClick={() => onOpen(book)}>
        <div className={`cover recent-reading-cover ${coverColor(index)}`}><BookCover book={book} /><span>{book.title.slice(0, 1)}</span><small>{book.format.toUpperCase()}</small></div>
        <div><strong title={book.title}>{book.title}</strong><small>{Math.round(book.progress * 100)}% · {book.author || book.format.toUpperCase()}</small>
          <div className="progress thin"><i style={{ width: `${book.progress * 100}%` }} /></div>
        </div>
      </button>)}
    </div>
  </aside>;
}

function Navigation({ books, section, onChange, compact = false }: { books: Book[]; section: Section; onChange: (section: Section) => void; compact?: boolean }) {
  const tree = useMemo(() => shelfTree(books), [books]);
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set(section.kind === "shelf" ? [`${section.shelfKind}/${section.shelf}`] : []));
  const toggle = (key: string) => setExpanded((current) => {
    const next = new Set(current);
    if (next.has(key)) next.delete(key); else next.add(key);
    return next;
  });
  const groups = [
    { kind: "comic" as const, label: "漫画", Icon: PanelsTopLeft },
    { kind: "book" as const, label: "图书", Icon: BookOpen },
  ];
  return <nav>
    <button className={`nav-item ${section.kind === "all" ? "active" : ""}`} onClick={() => onChange({ kind: "all" })}><Library size={18} />浏览全库</button>
    <button className={`nav-item ${section.kind === "recent" ? "active" : ""}`} onClick={() => onChange({ kind: "recent" })}><Clock3 size={18} />最近阅读</button>
    {compact && groups.map(({ kind, label, Icon }) => <button key={kind} className={`nav-item library-kind ${section.kind === "collection" && section.shelfKind === kind ? "active" : ""}`} onClick={() => onChange({ kind: "collection", shelfKind: kind })}><Icon size={18} />{label}</button>)}
    {!compact && <div className="shelf-navigation">
      <small>内容书架</small>
      {groups.map(({ kind, label, Icon }) => <div key={kind} className={`library-group ${kind}`}>
        <button className={`nav-item library-kind ${section.kind === "collection" && section.shelfKind === kind ? "active" : ""}`} onClick={() => onChange({ kind: "collection", shelfKind: kind })}><Icon size={18} /><span>{label}</span><small>{tree[kind].length}</small></button>
        {tree[kind].map(({ shelf, categories }) => {
          const key = `${kind}/${shelf}`;
          return <div key={key} className="shelf-branch">
            <button className={`nav-item ${section.kind === "shelf" && section.shelfKind === kind && section.shelf === shelf && !section.category ? "active" : ""}`} aria-expanded={expanded.has(key)} onClick={() => {
              onChange({ kind: "shelf", shelfKind: kind, shelf });
              toggle(key);
            }}><Folder size={16} /><span>{shelf}</span>{categories.length > 0 && (expanded.has(key) ? <ChevronDown size={14} /> : <ChevronRight size={14} />)}</button>
            {expanded.has(key) && categories.map((category) => <button key={category} className={`nav-item category ${section.kind === "shelf" && section.shelfKind === kind && section.shelf === shelf && section.category === category ? "active" : ""}`} onClick={() => onChange({ kind: "shelf", shelfKind: kind, shelf, category })}><span>{category}</span></button>)}
          </div>;
        })}
      </div>)}
    </div>}
  </nav>;
}

function SeriesShelf({ books, favoriteBooks, index, onOpen, onFavorite }: { books: Book[]; favoriteBooks: Book[]; index: number; onOpen: () => void; onFavorite: (books: Book[]) => Promise<void> }) {
  const ordered = [...books].sort((a, b) => a.file_name.localeCompare(b.file_name, undefined, { numeric: true }));
  const recent = ordered.filter((book) => book.progress_time).sort((a, b) => (b.progress_time ?? "").localeCompare(a.progress_time ?? ""))[0];
  const representative = recent ?? ordered[0];
  const allFavorite = favoriteBooks.length > 0 && favoriteBooks.every((book) => book.favorite);
  const partialFavorite = favoriteBooks.some((book) => book.favorite) && !allFavorite;
  const [busy, setBusy] = useState(false);
  const toggleFavorite = async (event: MouseEvent<HTMLButtonElement>) => {
    event.stopPropagation();
    setBusy(true);
    try { await onFavorite(favoriteBooks); } finally { setBusy(false); }
  };
  return <article className="book-card series-card series-book-card" style={{ "--delay": `${Math.min(index, 12) * 35}ms` } as CSSProperties}>
    <button className="series-card-main" aria-label="打开系列" onClick={onOpen}>
      <div className="series-stack"><div className={`cover ${coverColor(index)}`}><BookCover book={representative} /><span>{representative.series?.slice(0, 1)}</span><small>{ordered.length} 卷</small></div></div>
      <div className="book-meta"><h3 title={representative.series}>{representative.series}</h3><p>{ordered.length} 卷 · {recent ? "继续上次阅读" : representative.category || representative.shelf}</p>{representative.progress > 0 && <div className="progress thin"><i style={{ width: `${representative.progress * 100}%` }} /></div>}</div>
    </button>
    <button className={`series-favorite ${partialFavorite ? "partial" : ""}`} aria-label={allFavorite ? "取消收藏系列" : "收藏系列"} aria-pressed={allFavorite} disabled={busy} onClick={toggleFavorite}><Star size={16} fill={allFavorite || partialFavorite ? "currentColor" : "none"} /></button>
  </article>;
}

function VolumePicker({ books, onClose, onOpen }: { books: Book[]; onClose: () => void; onOpen: (book: Book) => void }) {
  const ordered = [...books].sort((a, b) => a.file_name.localeCompare(b.file_name, undefined, { numeric: true }));
  const latest = ordered.filter((book) => book.progress_time).sort((a, b) => (b.progress_time ?? "").localeCompare(a.progress_time ?? ""))[0];
  return <div className="modal-backdrop" onMouseDown={(event) => event.target === event.currentTarget && onClose()}>
    <section className="user-panel volume-picker" role="dialog" aria-modal="true" aria-label="选择漫画卷册">
      <header><div><small>{ordered[0].series}</small><h2>选择卷册</h2></div><button aria-label="关闭" onClick={onClose}><X size={18} /></button></header>
      <div className="volume-picker-grid">{ordered.map((book, index) => <button key={book.id} className="volume-choice" onClick={() => onOpen(book)}>
        <div className="volume-cover"><BookCover book={book} /><span>{index + 1}</span></div>
        <div className="volume-details"><strong>{fileStem(book.file_name)}</strong>
          {latest?.id === book.id ? <small className="last-read">上次读到 · {Math.round(book.progress * 100)}%</small> : book.progress_time ? <small>已读 · {Math.round(book.progress * 100)}%</small> : <small>尚未阅读</small>}
        </div>
      </button>)}</div>
    </section>
  </div>;
}

function BookCard({ book, index, onOpen, onDetails, onFavorite, viewMode }: { book: Book; index: number; onOpen: () => void; onDetails: () => void; onFavorite: () => Promise<void>; viewMode: ViewMode }) {
  const [busy, setBusy] = useState(false);
  const toggleFavorite = async (event: MouseEvent<HTMLButtonElement>) => {
    event.stopPropagation();
    setBusy(true);
    try { await onFavorite(); } finally { setBusy(false); }
  };
  return <article className={`book-card ${viewMode}`} style={{ "--delay": `${Math.min(index, 12) * 35}ms` } as CSSProperties}>
    <button className="book-card-main" onClick={onOpen} aria-label={`打开${book.title}`}>
      <div className={`cover ${coverColor(index)}`}><BookCover book={book} /><span>{book.title.slice(0, 1)}</span><small>{book.format.toUpperCase()}</small></div>
      <div className="book-meta"><h3 title={book.title}>{book.title}</h3><p>{book.author || formatSize(book.size)}</p>{book.progress > 0 && <div className="progress thin"><i style={{ width: `${book.progress * 100}%` }} /></div>}{viewMode === "list" && book.tags?.length ? <small className="book-tags">{book.tags.join(" · ")}</small> : null}</div>
    </button>
    <button className="book-favorite" aria-label={book.favorite ? `取消收藏${book.title}` : `收藏${book.title}`} aria-pressed={book.favorite} disabled={busy} onClick={toggleFavorite}><Star size={16} fill={book.favorite ? "currentColor" : "none"} /></button>
    <button className="book-card-details" aria-label={`查看${book.title}详情`} onClick={onDetails}><Info size={15} /></button>
  </article>;
}

function BookDetails({ book, onClose, onSaved }: { book: Book; onClose: () => void; onSaved: (book: Book) => void }) {
  const closeButton = useRef<HTMLButtonElement>(null);
  const [favorite, setFavorite] = useState(book.favorite);
  const [tags, setTags] = useState((book.tags ?? []).join(", "));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    closeButton.current?.focus();
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") onClose(); };
    window.addEventListener("keydown", onKey);
    return () => { window.removeEventListener("keydown", onKey); previous?.focus(); };
  }, [onClose]);
  const save = async () => {
    setBusy(true);
    setError("");
    try {
      const updated = await api<Book>(`/api/books/${book.id}/metadata`, {
        method: "PUT",
        body: JSON.stringify({ favorite, tags: tags.split(/[,，]/).map((value) => value.trim()).filter(Boolean) }),
      });
      onSaved(updated);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "保存失败");
    } finally {
      setBusy(false);
    }
  };
  return <div className="modal-backdrop" onMouseDown={(event) => event.target === event.currentTarget && onClose()}>
    <section className="user-panel book-details" role="dialog" aria-modal="true" aria-labelledby="book-details-title">
      <header><div><small>书籍详情</small><h2 id="book-details-title">{book.title}</h2></div><button ref={closeButton} aria-label="关闭详情" onClick={onClose}><X size={18} /></button></header>
      <div className="book-details-body">
        <div className={`cover book-details-cover ${coverColor(0)}`}><BookCover book={book} /><span>{book.title.slice(0, 1)}</span><small>{book.format.toUpperCase()}</small></div>
        <div className="book-details-info">
          <p className="book-details-author">{book.author || "作者未知"}{book.series ? ` · ${book.series}` : ""}</p>
          <dl><div><dt>阅读进度</dt><dd>{Math.round(book.progress * 100)}%</dd></div><div><dt>阅读时长</dt><dd>{formatDuration(book.reading_seconds ?? 0)}</dd></div><div><dt>文件大小</dt><dd>{formatSize(book.size)}</dd></div><div><dt>最后修改</dt><dd>{formatDate(book.modified)}</dd></div><div><dt>所在书架</dt><dd>{book.shelf}{book.category ? ` / ${book.category}` : ""}</dd></div></dl>
          <label className="favorite-field"><input type="checkbox" checked={favorite} onChange={(event) => setFavorite(event.target.checked)} /><Star size={16} fill={favorite ? "currentColor" : "none"} />加入收藏</label>
          <label className="tag-field"><span><Tag size={15} />标签</span><input value={tags} onChange={(event) => setTags(event.target.value)} placeholder="例如：科幻，待读" /></label>
        </div>
      </div>
      {error && <p className="error">{error}</p>}
      <button className="button primary" disabled={busy} onClick={save}>{busy ? "正在保存…" : "保存书籍信息"}</button>
    </section>
  </div>;
}

function Brand() {
  return <div className="brand"><span><Sparkles size={19} /></span><div><strong>微光阅</strong><small>Lumos Reader</small></div></div>;
}

function Loading() {
  return <div className="loading"><LoaderCircle className="spin" /><span>正在点亮书库…</span></div>;
}

function Login({ server, error, onLogin }: { server?: ServerInfo; error: string; onLogin: (password: string) => Promise<void> }) {
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    try { await onLogin(password); } finally { setBusy(false); }
  };
  return <div className="login-page"><div className="login-glow" /><form className="login-card" onSubmit={submit}>
    <Brand /><div className="login-copy"><h1>欢迎回来</h1><p>连接到 {server?.name ?? "你的私人书库"}</p></div>
    <label>访问密码<input autoFocus type="password" value={password} onChange={(event) => setPassword(event.target.value)} placeholder="输入服务端密码" /></label>
    {error && <p className="error">{error}</p>}
    <button className="button primary" disabled={busy}><LogIn size={17} />{busy ? "正在连接…" : "进入书库"}</button>
    <small>客户端只保存服务端地址，书籍始终留在 NAS。</small>
  </form></div>;
}

function shelfTree(books: Book[]) {
  const shelves = { book: new Map<string, Set<string>>(), comic: new Map<string, Set<string>>() };
  for (const book of books) {
    const group = shelves[book.shelf_kind];
    const categories = group.get(book.shelf) ?? new Set<string>();
    if (book.category) categories.add(book.category);
    group.set(book.shelf, categories);
  }
  const sorted = (group: Map<string, Set<string>>) => [...group].sort(([a], [b]) => a.localeCompare(b, "zh-CN")).map(([shelf, categories]) => ({ shelf, categories: [...categories].sort((a, b) => a.localeCompare(b, "zh-CN")) }));
  return { book: sorted(shelves.book), comic: sorted(shelves.comic) };
}

function groupSeries(books: Book[]) {
  const groups = new Map<string, Book[]>();
  const standalone: Book[] = [];
  for (const book of books) {
    if (book.shelf_kind !== "comic" || !book.series) standalone.push(book);
    else {
      const key = seriesKey(book);
      const group = groups.get(key);
      if (group) group.push(book);
      else groups.set(key, [book]);
    }
  }
  return { series: [...groups.values()], standalone };
}

function seriesKey(book: Book) {
  return `${book.shelf_kind}/${book.shelf}/${book.category ?? ""}/${book.series ?? ""}`;
}

function sectionKey(section: Section) {
  if (section.kind === "collection") return `${section.kind}/${section.shelfKind}`;
  return section.kind === "shelf" ? `${section.kind}/${section.shelfKind}/${section.shelf}/${section.category ?? ""}` : section.kind;
}

function sectionLabel(section: Section) {
  if (section.kind === "recent") return "阅读足迹";
  if (section.kind === "collection") return section.shelfKind === "comic" ? "漫画" : "图书";
  if (section.kind === "shelf") return section.category ? `${section.shelf} / ${section.category}` : section.shelf;
  return "全部书籍";
}

function heading(section: Section, searching: string, works: number) {
  if (searching) return `找到 ${works} 部作品`;
  if (section.kind === "recent") return `${works} 部最近读过`;
  return `${works} 部作品`;
}

function compareBooks(a: Book, b: Book, mode: SortMode) {
  if (mode === "title") return a.title.localeCompare(b.title, "zh-CN", { numeric: true });
  if (mode === "progress") return b.progress - a.progress || a.title.localeCompare(b.title, "zh-CN");
  if (mode === "size") return b.size - a.size || a.title.localeCompare(b.title, "zh-CN");
  return (b.progress_time ?? b.modified).localeCompare(a.progress_time ?? a.modified) || a.title.localeCompare(b.title, "zh-CN");
}

function coverColor(index: number) {
  return ["sage", "ink", "sand", "mist"][index % 4];
}

function formatSize(bytes: number) {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

function formatDuration(seconds: number) {
  if (seconds < 60) return `${seconds} 秒`;
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds % 3600 / 60);
  return hours ? `${hours} 小时 ${minutes} 分` : `${minutes} 分钟`;
}

function formatDate(value: string) {
  return new Intl.DateTimeFormat("zh-CN", { dateStyle: "medium" }).format(new Date(value));
}

export default App;
