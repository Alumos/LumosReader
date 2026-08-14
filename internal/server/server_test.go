package server

import (
	"archive/zip"
	"bytes"
	"compress/gzip"
	"encoding/json"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"testing/fstest"
	"time"
)

func TestLibraryScanAndNaturalOrder(t *testing.T) {
	root := t.TempDir()
	for _, name := range []string{"page10.cbz", "page2.cbz", "ignored.md"} {
		if err := os.WriteFile(filepath.Join(root, name), nil, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	library := newLibrary(root)
	count, err := library.Scan()
	if err != nil {
		t.Fatal(err)
	}
	if count != 2 {
		t.Fatalf("got %d books, want 2", count)
	}
	if naturalKey("page2.jpg") >= naturalKey("page10.jpg") {
		t.Fatal("natural page order is incorrect")
	}
}

func TestRelativeLibraryRoot(t *testing.T) {
	root := t.TempDir()
	t.Chdir(root)
	directory := filepath.Join("library", "冒險")
	if err := os.MkdirAll(directory, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(directory, "book.cbz"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	library := newLibrary("./library")
	if _, err := library.Scan(Bookshelf{Name: "冒險", Path: "冒險"}); err != nil {
		t.Fatal(err)
	}
}

func TestDiscoverDirectoriesIncludesFullTree(t *testing.T) {
	root := t.TempDir()
	deep := filepath.Join(root, "漫画", "爱情", "作品", "卷册")
	if err := os.MkdirAll(deep, 0o700); err != nil {
		t.Fatal(err)
	}
	directories, err := discoverDirectories(root)
	if err != nil {
		t.Fatal(err)
	}
	want := filepath.ToSlash(strings.TrimPrefix(deep, root+string(filepath.Separator)))
	if !slices.Contains(directories, want) {
		t.Fatalf("directory tree omitted %q: %v", want, directories)
	}
}

func TestProgressRoundTrip(t *testing.T) {
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	want := Progress{BookID: "book", Position: .25, Locator: "page-2", UpdatedAt: time.Now().UTC().Round(0), DeviceID: "android-test"}
	if err := store.SaveProgress(want); err != nil {
		t.Fatal(err)
	}
	got, found, err := store.Progress(want.BookID)
	if err != nil || !found {
		t.Fatalf("read progress: found=%v err=%v", found, err)
	}
	if got != want {
		t.Fatalf("got %#v, want %#v", got, want)
	}
}

func TestBookQueryAndBatchMetadataAPI(t *testing.T) {
	root := t.TempDir()
	for _, name := range []string{"alpha.txt", "beta.txt", "gamma.txt"} {
		if err := os.WriteFile(filepath.Join(root, name), []byte(name), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	a := newApp(config{libraryDir: root}, store, fstest.MapFS{"index.html": &fstest.MapFile{Data: []byte("ok")}})
	if _, err := a.scan(); err != nil {
		t.Fatal(err)
	}
	books := a.library.List()
	if len(books) != 3 {
		t.Fatalf("got %d books, want 3", len(books))
	}
	alphaID := ""
	for _, book := range books {
		if book.Title == "alpha" {
			alphaID = book.ID
			break
		}
	}
	if alphaID == "" {
		t.Fatal("alpha book was not scanned")
	}
	if err := store.SaveMetadata(alphaID, BookMetadata{Favorite: true, Tags: []string{"待读"}}); err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/books?q=alpha&favorite=true&page=1&page_size=1", nil)
	response := httptest.NewRecorder()
	a.routes().ServeHTTP(response, request)
	var page struct {
		Books    []Book `json:"books"`
		Count    int    `json:"count"`
		Total    int    `json:"total"`
		PageSize int    `json:"page_size"`
	}
	if response.Code != http.StatusOK || json.NewDecoder(response.Body).Decode(&page) != nil || page.Count != 1 || page.Total != 1 || page.PageSize != 1 || page.Books[0].Title != "alpha" {
		t.Fatalf("unexpected filtered page: %d %#v %s", response.Code, page, response.Body.String())
	}
	batch := httptest.NewRequest(http.MethodPost, "/api/books/batch-metadata", strings.NewReader(`{"ids":["`+books[1].ID+`","`+books[2].ID+`"],"favorite":true,"tags":["科幻"]}`))
	batch.Header.Set("Content-Type", "application/json")
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, batch)
	if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), `"count":2`) {
		t.Fatalf("unexpected batch response: %d %s", response.Code, response.Body.String())
	}
	for _, book := range books[1:] {
		metadata, found, err := store.Metadata(book.ID)
		if err != nil || !found || !metadata.Favorite || !slices.Equal(metadata.Tags, []string{"科幻"}) {
			t.Fatalf("batch metadata missing for %s: %#v found=%v err=%v", book.ID, metadata, found, err)
		}
	}
}

func TestAnnotationAPI(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "book.txt"), []byte("content"), 0o600); err != nil {
		t.Fatal(err)
	}
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	a := newApp(config{libraryDir: root}, store, fstest.MapFS{"index.html": &fstest.MapFile{Data: []byte("ok")}})
	if _, err := a.scan(); err != nil {
		t.Fatal(err)
	}
	book := a.library.List()[0]
	emptyRead := httptest.NewRequest(http.MethodGet, "/api/books/"+book.ID+"/annotations", nil)
	emptyResponse := httptest.NewRecorder()
	a.routes().ServeHTTP(emptyResponse, emptyRead)
	var emptyList struct {
		Annotations []Annotation `json:"annotations"`
	}
	if emptyResponse.Code != http.StatusOK || json.NewDecoder(emptyResponse.Body).Decode(&emptyList) != nil || emptyList.Annotations == nil {
		t.Fatalf("unexpected empty annotation list: %d %s", emptyResponse.Code, emptyResponse.Body.String())
	}
	create := httptest.NewRequest(http.MethodPost, "/api/books/"+book.ID+"/annotations", strings.NewReader(`{"kind":"highlight","locator":"epubcfi(/6/2!/4/2)","text":"一段文字","color":"#f1cf69"}`))
	create.Header.Set("Content-Type", "application/json")
	create.Header.Set("X-Lumos-Device-ID", "web-test")
	response := httptest.NewRecorder()
	a.routes().ServeHTTP(response, create)
	var annotation Annotation
	if response.Code != http.StatusCreated || json.NewDecoder(response.Body).Decode(&annotation) != nil || annotation.ID == "" || annotation.DeviceID != "" {
		t.Fatalf("unexpected annotation response: %d %#v %s", response.Code, annotation, response.Body.String())
	}
	read := httptest.NewRequest(http.MethodGet, "/api/books/"+book.ID+"/annotations", nil)
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, read)
	var list struct {
		Annotations []Annotation `json:"annotations"`
	}
	if response.Code != http.StatusOK || json.NewDecoder(response.Body).Decode(&list) != nil || len(list.Annotations) != 1 || list.Annotations[0].Text != "一段文字" {
		t.Fatalf("unexpected annotation list: %d %#v %s", response.Code, list, response.Body.String())
	}
	update := httptest.NewRequest(http.MethodPut, "/api/books/"+book.ID+"/annotations/"+annotation.ID, strings.NewReader(`{"kind":"note","locator":"json-locator","note":"我的想法"}`))
	update.Header.Set("Content-Type", "application/json")
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, update)
	if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), `"kind":"note"`) || !strings.Contains(response.Body.String(), `"我的想法"`) {
		t.Fatalf("unexpected annotation update: %d %s", response.Code, response.Body.String())
	}
	remove := httptest.NewRequest(http.MethodDelete, "/api/books/"+book.ID+"/annotations/"+annotation.ID, nil)
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, remove)
	if response.Code != http.StatusNoContent {
		t.Fatalf("unexpected annotation delete: %d %s", response.Code, response.Body.String())
	}
}

func TestBookMetadataRoundTrip(t *testing.T) {
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	want := BookMetadata{Favorite: true, Tags: []string{"科幻", "待读"}}
	if err := store.SaveMetadata("book", want); err != nil {
		t.Fatal(err)
	}
	got, found, err := store.Metadata("book")
	if err != nil || !found || !slices.Equal(got.Tags, want.Tags) || got.Favorite != want.Favorite {
		t.Fatalf("got %#v found=%v err=%v", got, found, err)
	}
}

func TestDecodeJSONRejectsTrailingValue(t *testing.T) {
	request := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(`{"seconds":1}{"seconds":2}`))
	var target struct {
		Seconds int `json:"seconds"`
	}
	if err := decodeJSON(request, &target); err == nil {
		t.Fatal("trailing JSON must be rejected")
	}
}

func TestScanStatus(t *testing.T) {
	root := t.TempDir()
	a := newApp(config{libraryDir: root}, nil, fstest.MapFS{"index.html": &fstest.MapFile{Data: []byte("ok")}})
	request := httptest.NewRequest(http.MethodGet, "/api/scan", nil)
	response := httptest.NewRecorder()
	a.routes().ServeHTTP(response, request)
	if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), `"status":"idle"`) {
		t.Fatalf("unexpected scan status: %d %s", response.Code, response.Body.String())
	}
}

func TestBookMetadataAPI(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "book.txt"), []byte("content"), 0o600); err != nil {
		t.Fatal(err)
	}
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	a := newApp(config{libraryDir: root}, store, fstest.MapFS{"index.html": &fstest.MapFile{Data: []byte("ok")}})
	if _, err := a.scan(); err != nil {
		t.Fatal(err)
	}
	book := a.library.List()[0]
	update := httptest.NewRequest(http.MethodPut, "/api/books/"+book.ID+"/metadata", strings.NewReader(`{"favorite":true,"tags":[" 科幻 ","科幻","待读"]}`))
	update.Header.Set("Content-Type", "application/json")
	response := httptest.NewRecorder()
	a.routes().ServeHTTP(response, update)
	if response.Code != http.StatusOK {
		t.Fatalf("metadata update status %d: %s", response.Code, response.Body.String())
	}
	read := httptest.NewRequest(http.MethodGet, "/api/books/"+book.ID, nil)
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, read)
	if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), `"favorite":true`) || !strings.Contains(response.Body.String(), `"tags":["科幻","待读"]`) {
		t.Fatalf("metadata was not returned: %d %s", response.Code, response.Body.String())
	}
	invalid := httptest.NewRequest(http.MethodPut, "/api/books/"+book.ID+"/metadata", strings.NewReader(`{"favorite":false,"tags":["`+strings.Repeat("x", 65)+`"]}`))
	invalid.Header.Set("Content-Type", "application/json")
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, invalid)
	if response.Code != http.StatusBadRequest {
		t.Fatalf("overlong tag status %d: %s", response.Code, response.Body.String())
	}
}

func TestBookshelfClassificationAndReadingStats(t *testing.T) {
	root := t.TempDir()
	directory := filepath.Join(root, "漫画", "爱情", "躲在超市后门抽烟的两人")
	if err := os.MkdirAll(directory, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(directory, "第01卷.cbz"), nil, 0o600); err != nil {
		t.Fatal(err)
	}
	library := newLibrary(root)
	if _, err := library.Scan(Bookshelf{Name: "漫画馆", Path: "漫画"}); err != nil {
		t.Fatal(err)
	}
	book := library.List()[0]
	if book.FileName != "第01卷.cbz" || book.Shelf != "漫画馆" || book.ShelfKind != "comic" || book.Category != "爱情" || book.Series != "躲在超市后门抽烟的两人" || book.PageDirection != "rtl" {
		t.Fatalf("unexpected classification: %#v", book)
	}
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	now := time.Now()
	if err := store.AddReadingTime(book.ID, 30, now); err != nil {
		t.Fatal(err)
	}
	if err := store.AddReadingTime(book.ID, 15, now); err != nil {
		t.Fatal(err)
	}
	stats, err := store.ReadingStats(now)
	if err != nil || stats.TodaySeconds != 45 || stats.TotalSeconds != 45 || len(stats.Books) != 1 {
		t.Fatalf("unexpected stats: %#v err=%v", stats, err)
	}
}

func TestBookshelfKindRoundTrip(t *testing.T) {
	store, err := openStore(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	want := []Bookshelf{{Name: "漫画", Path: "漫画", Kind: "comic"}}
	if err := store.ReplaceShelves(want); err != nil {
		t.Fatal(err)
	}
	got, err := store.Shelves()
	if err != nil || len(got) != 1 || got[0] != want[0] {
		t.Fatalf("got %#v, want %#v, err=%v", got, want, err)
	}
}

func TestEPUBMetadata(t *testing.T) {
	filename := filepath.Join(t.TempDir(), "book.epub")
	file, err := os.Create(filename)
	if err != nil {
		t.Fatal(err)
	}
	archive := zip.NewWriter(file)
	if err := archive.AddFS(os.DirFS("testdata/demo-epub")); err != nil {
		t.Fatal(err)
	}
	if err := archive.Close(); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	metadata, err := readEPUBMetadata(filename)
	if err != nil {
		t.Fatal(err)
	}
	if metadata.Title != "微光阅读样章" || metadata.Author != "Alumos" || metadata.Cover != "OEBPS/cover.svg" {
		t.Fatalf("unexpected metadata: %#v", metadata)
	}
}

func TestFixedLayoutEPUBMetadata(t *testing.T) {
	filename := filepath.Join(t.TempDir(), "fixed.epub")
	file, err := os.Create(filename)
	if err != nil {
		t.Fatal(err)
	}
	archive := zip.NewWriter(file)
	if err := archive.AddFS(os.DirFS("testdata/fixed-layout-epub")); err != nil {
		t.Fatal(err)
	}
	if err := archive.Close(); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	metadata, err := readEPUBMetadata(filename)
	if err != nil || !metadata.FixedLayout || metadata.Title != "固定版式测试" || metadata.Direction != "rtl" {
		t.Fatalf("unexpected fixed-layout metadata: %#v err=%v", metadata, err)
	}
}

func TestAutomaticShelfKindUsesFixedLayout(t *testing.T) {
	root := t.TempDir()
	directory := filepath.Join(root, "novels")
	if err := os.MkdirAll(directory, 0o700); err != nil {
		t.Fatal(err)
	}
	filename := filepath.Join(directory, "volume.epub")
	file, err := os.Create(filename)
	if err != nil {
		t.Fatal(err)
	}
	archive := zip.NewWriter(file)
	if err := archive.AddFS(os.DirFS("testdata/fixed-layout-epub")); err != nil {
		t.Fatal(err)
	}
	if err := archive.Close(); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}

	library := newLibrary(root)
	if _, err := library.Scan(); err != nil {
		t.Fatal(err)
	}
	book := library.List()[0]
	if book.ShelfKind != "comic" {
		t.Fatalf("fixed-layout EPUB should be comic in auto mode: %#v", book)
	}
}

func TestComicEPUBMetadata(t *testing.T) {
	root := t.TempDir()
	directory := filepath.Join(root, "冒險", "系列")
	if err := os.MkdirAll(directory, 0o700); err != nil {
		t.Fatal(err)
	}
	filename := filepath.Join(directory, "comic.epub")
	file, err := os.Create(filename)
	if err != nil {
		t.Fatal(err)
	}
	archive := zip.NewWriter(file)
	entries := map[string]string{
		"META-INF/container.xml": `<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>`,
		"book.opf":               `<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>漫画</dc:title><dc:series>系列</dc:series><meta property="rendition:layout">pre-paginated</meta><meta name="book-type" content="comic"/></metadata><manifest></manifest><spine page-progression-direction="rtl"></spine></package>`,
	}
	for name, content := range entries {
		writer, err := archive.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := writer.Write([]byte(content)); err != nil {
			t.Fatal(err)
		}
	}
	if err := archive.Close(); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	metadata, err := readEPUBMetadata(filename)
	if err != nil || !metadata.FixedLayout || metadata.Direction != "rtl" || metadata.Series != "系列" {
		t.Fatalf("unexpected comic metadata: %#v err=%v", metadata, err)
	}
	library := newLibrary(root)
	for range 2 {
		if _, err := library.Scan(Bookshelf{Name: "冒險", Path: "冒險"}); err != nil {
			t.Fatal(err)
		}
	}
	book := library.List()[0]
	if book.Category != "" || book.Series != "系列" || book.ShelfKind != "comic" || !book.FixedLayout || book.PageDirection != "rtl" {
		t.Fatalf("series folder leaked into navigation: %#v", book)
	}
}

func TestEPUBNeverUsesImagePageAPI(t *testing.T) {
	root := t.TempDir()
	filename := filepath.Join(root, "comic.epub")
	if err := os.WriteFile(filename, []byte("not needed for route validation"), 0o600); err != nil {
		t.Fatal(err)
	}
	library := newLibrary(root)
	if _, err := library.Scan(); err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/books/"+library.List()[0].ID+"/pages", nil)
	response := httptest.NewRecorder()
	(&app{library: library}).routes().ServeHTTP(response, request)
	if response.Code != http.StatusBadRequest {
		t.Fatalf("EPUB must be rendered by foliate-js, pages endpoint returned %d", response.Code)
	}
}

func TestContentRangeAndSecurityHeaders(t *testing.T) {
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "book.epub"), []byte("0123456789"), 0o600); err != nil {
		t.Fatal(err)
	}
	library := newLibrary(root)
	if _, err := library.Scan(); err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/books/"+library.List()[0].ID+"/content", nil)
	request.Header.Set("Range", "bytes=2-5")
	response := httptest.NewRecorder()
	(&app{library: library}).routes().ServeHTTP(response, request)
	if response.Code != http.StatusPartialContent || response.Body.String() != "2345" {
		t.Fatalf("got status %d body %q", response.Code, response.Body.String())
	}
	if csp := response.Header().Get("Content-Security-Policy"); response.Header().Get("Content-Range") != "bytes 2-5/10" || !strings.Contains(csp, "connect-src 'self' blob:") || !strings.Contains(csp, "frame-ancestors 'self'") {
		t.Fatalf("missing range or security headers: %v", response.Header())
	}
	if response.Header().Get("Cache-Control") != "private, max-age=3600" {
		t.Fatalf("book content should use a short private cache: %v", response.Header())
	}
}

func TestJSONResponsesUseGzipWhenAccepted(t *testing.T) {
	request := httptest.NewRequest(http.MethodGet, "/api/server", nil)
	request.Header.Set("Accept-Encoding", "gzip")
	response := httptest.NewRecorder()
	(&app{}).routes().ServeHTTP(response, request)
	if response.Header().Get("Content-Encoding") != "gzip" || response.Header().Get("Vary") != "Accept-Encoding" {
		t.Fatalf("expected gzip response: %v", response.Header())
	}
	reader, err := gzip.NewReader(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	decompressed, err := io.ReadAll(reader)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(decompressed), `"api_version":4`) {
		t.Fatalf("unexpected gzip body: %s", decompressed)
	}
}

func TestFontUploadAndDownload(t *testing.T) {
	fonts := t.TempDir()
	var body bytes.Buffer
	form := multipart.NewWriter(&body)
	file, err := form.CreateFormFile("font", "reader.ttf")
	if err != nil {
		t.Fatal(err)
	}
	fontData := "\x00\x01\x00\x00font-data"
	if _, err := file.Write([]byte(fontData)); err != nil {
		t.Fatal(err)
	}
	if err := form.Close(); err != nil {
		t.Fatal(err)
	}
	a := &app{cfg: config{fontsDir: fonts}}
	upload := httptest.NewRequest(http.MethodPost, "/api/fonts", &body)
	upload.Header.Set("Content-Type", form.FormDataContentType())
	response := httptest.NewRecorder()
	a.routes().ServeHTTP(response, upload)
	if response.Code != http.StatusCreated {
		t.Fatalf("upload status %d: %s", response.Code, response.Body.String())
	}
	download := httptest.NewRequest(http.MethodGet, "/api/fonts/reader.ttf", nil)
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, download)
	if response.Code != http.StatusOK || response.Body.String() != fontData {
		t.Fatalf("download status %d: %q", response.Code, response.Body.String())
	}
	if err := os.WriteFile(filepath.Join(fonts, "mounted.otf"), []byte("OTTOfont-data"), 0o640); err != nil {
		t.Fatal(err)
	}
	list := httptest.NewRequest(http.MethodGet, "/api/fonts", nil)
	response = httptest.NewRecorder()
	a.routes().ServeHTTP(response, list)
	if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), "mounted.otf") {
		t.Fatalf("mounted font was not discovered: %d %s", response.Code, response.Body.String())
	}
}
