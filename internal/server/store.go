package server

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"time"

	_ "modernc.org/sqlite"
)

type Progress struct {
	BookID    string    `json:"book_id"`
	Position  float64   `json:"position"`
	Locator   string    `json:"locator,omitempty"`
	UpdatedAt time.Time `json:"updated_at,omitzero"`
	DeviceID  string    `json:"-"`
}

type BookMetadata struct {
	Favorite bool     `json:"favorite"`
	Tags     []string `json:"tags"`
}

type Annotation struct {
	ID        string    `json:"id"`
	BookID    string    `json:"book_id"`
	Kind      string    `json:"kind"`
	Locator   string    `json:"locator"`
	Text      string    `json:"text,omitempty"`
	Note      string    `json:"note,omitempty"`
	Color     string    `json:"color,omitempty"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`
	DeviceID  string    `json:"-"`
}

type Bookshelf struct {
	Name string `json:"name"`
	Path string `json:"path"`
	Kind string `json:"kind"`
}

type ReadingDay struct {
	Date    string `json:"date"`
	Seconds int    `json:"seconds"`
}

type BookReading struct {
	BookID  string `json:"book_id"`
	Title   string `json:"title,omitempty"`
	Seconds int    `json:"seconds"`
}

type ReadingStats struct {
	TotalSeconds int           `json:"total_seconds"`
	TodaySeconds int           `json:"today_seconds"`
	Days         []ReadingDay  `json:"days"`
	Books        []BookReading `json:"books"`
}

type store struct {
	db *sql.DB
}

func openStore(path string) (*store, error) {
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)")
	if err != nil {
		return nil, err
	}
	// ponytail: one connection avoids SQLite write contention; raise it only after API throughput needs measurement.
	db.SetMaxOpenConns(1)
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS progress (
		book_id TEXT PRIMARY KEY,
		position REAL NOT NULL,
		locator TEXT NOT NULL DEFAULT '',
		updated_at TEXT NOT NULL,
		device_id TEXT NOT NULL DEFAULT ''
	);
	CREATE TABLE IF NOT EXISTS shelves (
		name TEXT PRIMARY KEY,
		path TEXT NOT NULL UNIQUE,
		kind TEXT NOT NULL DEFAULT 'auto',
		sort_order INTEGER NOT NULL
	);
	CREATE TABLE IF NOT EXISTS reading_time (
		book_id TEXT NOT NULL,
		day TEXT NOT NULL,
		seconds INTEGER NOT NULL,
		PRIMARY KEY (book_id, day)
	);
	CREATE TABLE IF NOT EXISTS book_metadata (
		book_id TEXT PRIMARY KEY,
		favorite INTEGER NOT NULL DEFAULT 0,
		tags TEXT NOT NULL DEFAULT '[]'
	);
	CREATE TABLE IF NOT EXISTS annotations (
		id TEXT PRIMARY KEY,
		book_id TEXT NOT NULL,
		kind TEXT NOT NULL,
		locator TEXT NOT NULL,
		text TEXT NOT NULL DEFAULT '',
		note TEXT NOT NULL DEFAULT '',
		color TEXT NOT NULL DEFAULT '',
		created_at TEXT NOT NULL,
		updated_at TEXT NOT NULL,
		device_id TEXT NOT NULL DEFAULT ''
	);
	CREATE INDEX IF NOT EXISTS annotations_book_idx ON annotations(book_id, updated_at DESC);
	CREATE INDEX IF NOT EXISTS reading_time_day_idx ON reading_time(day)`); err != nil {
		db.Close()
		return nil, err
	}
	var hasShelfKind int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('shelves') WHERE name = 'kind'`).Scan(&hasShelfKind); err != nil {
		db.Close()
		return nil, err
	}
	if hasShelfKind == 0 {
		if _, err := db.Exec(`ALTER TABLE shelves ADD COLUMN kind TEXT NOT NULL DEFAULT 'auto'`); err != nil {
			db.Close()
			return nil, err
		}
	}
	var hasProgressDeviceID int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('progress') WHERE name = 'device_id'`).Scan(&hasProgressDeviceID); err != nil {
		db.Close()
		return nil, err
	}
	if hasProgressDeviceID == 0 {
		if _, err := db.Exec(`ALTER TABLE progress ADD COLUMN device_id TEXT NOT NULL DEFAULT ''`); err != nil {
			db.Close()
			return nil, err
		}
	}
	return &store{db: db}, nil
}

func (s *store) Close() error {
	return s.db.Close()
}

func (s *store) AllProgress() (map[string]Progress, error) {
	rows, err := s.db.Query(`SELECT book_id, position, locator, updated_at, device_id FROM progress`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := make(map[string]Progress)
	for rows.Next() {
		progress, err := scanProgress(rows)
		if err != nil {
			return nil, err
		}
		items[progress.BookID] = progress
	}
	return items, rows.Err()
}

func (s *store) Progress(bookID string) (Progress, bool, error) {
	progress, err := scanProgress(s.db.QueryRow(`SELECT book_id, position, locator, updated_at, device_id FROM progress WHERE book_id = ?`, bookID))
	if err == sql.ErrNoRows {
		return Progress{}, false, nil
	}
	return progress, err == nil, err
}

func (s *store) SaveProgress(progress Progress) error {
	_, err := s.db.Exec(`INSERT INTO progress (book_id, position, locator, updated_at, device_id) VALUES (?, ?, ?, ?, ?)
		ON CONFLICT(book_id) DO UPDATE SET position = excluded.position, locator = excluded.locator, updated_at = excluded.updated_at, device_id = excluded.device_id`,
		progress.BookID, progress.Position, progress.Locator, progress.UpdatedAt.Format(time.RFC3339Nano), progress.DeviceID)
	return err
}

func (s *store) Metadata(bookID string) (BookMetadata, bool, error) {
	var metadata BookMetadata
	var favorite int
	var tags string
	if err := s.db.QueryRow(`SELECT favorite, tags FROM book_metadata WHERE book_id = ?`, bookID).Scan(&favorite, &tags); err == sql.ErrNoRows {
		return BookMetadata{}, false, nil
	} else if err != nil {
		return BookMetadata{}, false, err
	}
	if err := json.Unmarshal([]byte(tags), &metadata.Tags); err != nil {
		return BookMetadata{}, false, fmt.Errorf("parse book metadata tags: %w", err)
	}
	metadata.Favorite = favorite != 0
	return metadata, true, nil
}

func (s *store) AllMetadata() (map[string]BookMetadata, error) {
	rows, err := s.db.Query(`SELECT book_id, favorite, tags FROM book_metadata`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	metadata := make(map[string]BookMetadata)
	for rows.Next() {
		var bookID, tags string
		var favorite int
		if err := rows.Scan(&bookID, &favorite, &tags); err != nil {
			return nil, err
		}
		var values []string
		if err := json.Unmarshal([]byte(tags), &values); err != nil {
			return nil, fmt.Errorf("parse book metadata tags: %w", err)
		}
		metadata[bookID] = BookMetadata{Favorite: favorite != 0, Tags: values}
	}
	return metadata, rows.Err()
}

func (s *store) AllReadingSeconds() (map[string]int, error) {
	rows, err := s.db.Query(`SELECT book_id, COALESCE(SUM(seconds), 0) FROM reading_time GROUP BY book_id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	seconds := make(map[string]int)
	for rows.Next() {
		var bookID string
		var total int
		if err := rows.Scan(&bookID, &total); err != nil {
			return nil, err
		}
		seconds[bookID] = total
	}
	return seconds, rows.Err()
}

func (s *store) ReadingSeconds(bookID string) (int, error) {
	var seconds int
	err := s.db.QueryRow(`SELECT COALESCE(SUM(seconds), 0) FROM reading_time WHERE book_id = ?`, bookID).Scan(&seconds)
	return seconds, err
}

func (s *store) SaveMetadata(bookID string, metadata BookMetadata) error {
	tags, err := json.Marshal(metadata.Tags)
	if err != nil {
		return err
	}
	favorite := 0
	if metadata.Favorite {
		favorite = 1
	}
	_, err = s.db.Exec(`INSERT INTO book_metadata (book_id, favorite, tags) VALUES (?, ?, ?)
		ON CONFLICT(book_id) DO UPDATE SET favorite = excluded.favorite, tags = excluded.tags`, bookID, favorite, string(tags))
	return err
}

func (s *store) SaveMetadataBatch(updates map[string]BookMetadata) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for bookID, metadata := range updates {
		tags, err := json.Marshal(metadata.Tags)
		if err != nil {
			return err
		}
		favorite := 0
		if metadata.Favorite {
			favorite = 1
		}
		if _, err := tx.Exec(`INSERT INTO book_metadata (book_id, favorite, tags) VALUES (?, ?, ?)
			ON CONFLICT(book_id) DO UPDATE SET favorite = excluded.favorite, tags = excluded.tags`, bookID, favorite, string(tags)); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *store) Annotations(bookID string) ([]Annotation, error) {
	rows, err := s.db.Query(`SELECT id, book_id, kind, locator, text, note, color, created_at, updated_at, device_id
		FROM annotations WHERE book_id = ? ORDER BY updated_at DESC, id DESC`, bookID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := make([]Annotation, 0)
	for rows.Next() {
		item, err := scanAnnotation(rows)
		if err != nil {
			return nil, err
		}
		items = append(items, item)
	}
	return items, rows.Err()
}

func (s *store) Annotation(bookID, id string) (Annotation, bool, error) {
	annotation, err := scanAnnotation(s.db.QueryRow(`SELECT id, book_id, kind, locator, text, note, color, created_at, updated_at, device_id
		FROM annotations WHERE book_id = ? AND id = ?`, bookID, id))
	if err == sql.ErrNoRows {
		return Annotation{}, false, nil
	}
	return annotation, err == nil, err
}

func (s *store) SaveAnnotation(annotation Annotation) error {
	_, err := s.db.Exec(`INSERT INTO annotations (id, book_id, kind, locator, text, note, color, created_at, updated_at, device_id)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`, annotation.ID, annotation.BookID, annotation.Kind, annotation.Locator,
		annotation.Text, annotation.Note, annotation.Color, annotation.CreatedAt.Format(time.RFC3339Nano), annotation.UpdatedAt.Format(time.RFC3339Nano), annotation.DeviceID)
	return err
}

func (s *store) UpdateAnnotation(annotation Annotation) (bool, error) {
	result, err := s.db.Exec(`UPDATE annotations SET kind = ?, locator = ?, text = ?, note = ?, color = ?, updated_at = ?, device_id = ?
		WHERE id = ? AND book_id = ?`, annotation.Kind, annotation.Locator, annotation.Text, annotation.Note, annotation.Color,
		annotation.UpdatedAt.Format(time.RFC3339Nano), annotation.DeviceID, annotation.ID, annotation.BookID)
	if err != nil {
		return false, err
	}
	count, err := result.RowsAffected()
	return count > 0, err
}

func (s *store) DeleteAnnotation(bookID, id string) (bool, error) {
	result, err := s.db.Exec(`DELETE FROM annotations WHERE book_id = ? AND id = ?`, bookID, id)
	if err != nil {
		return false, err
	}
	count, err := result.RowsAffected()
	return count > 0, err
}

func (s *store) Shelves() ([]Bookshelf, error) {
	rows, err := s.db.Query(`SELECT name, path, kind FROM shelves ORDER BY sort_order`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var shelves []Bookshelf
	for rows.Next() {
		var shelf Bookshelf
		if err := rows.Scan(&shelf.Name, &shelf.Path, &shelf.Kind); err != nil {
			return nil, err
		}
		shelves = append(shelves, shelf)
	}
	return shelves, rows.Err()
}

func (s *store) ReplaceShelves(shelves []Bookshelf) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`DELETE FROM shelves`); err != nil {
		return err
	}
	for index, shelf := range shelves {
		if _, err := tx.Exec(`INSERT INTO shelves (name, path, kind, sort_order) VALUES (?, ?, ?, ?)`, shelf.Name, shelf.Path, shelf.Kind, index); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *store) AddReadingTime(bookID string, seconds int, now time.Time) error {
	_, err := s.db.Exec(`INSERT INTO reading_time (book_id, day, seconds) VALUES (?, ?, ?)
		ON CONFLICT(book_id, day) DO UPDATE SET seconds = seconds + excluded.seconds`,
		bookID, now.Format(time.DateOnly), seconds)
	return err
}

func (s *store) ReadingStats(now time.Time) (ReadingStats, error) {
	var stats ReadingStats
	if err := s.db.QueryRow(`SELECT COALESCE(SUM(seconds), 0), COALESCE(SUM(CASE WHEN day = ? THEN seconds ELSE 0 END), 0) FROM reading_time`, now.Format(time.DateOnly)).Scan(&stats.TotalSeconds, &stats.TodaySeconds); err != nil {
		return stats, err
	}
	rows, err := s.db.Query(`SELECT day, SUM(seconds) FROM reading_time WHERE day >= ? GROUP BY day ORDER BY day`, now.AddDate(0, 0, -29).Format(time.DateOnly))
	if err != nil {
		return stats, err
	}
	for rows.Next() {
		var day ReadingDay
		if err := rows.Scan(&day.Date, &day.Seconds); err != nil {
			rows.Close()
			return stats, err
		}
		stats.Days = append(stats.Days, day)
	}
	if err := rows.Close(); err != nil {
		return stats, err
	}
	rows, err = s.db.Query(`SELECT book_id, SUM(seconds) FROM reading_time GROUP BY book_id ORDER BY SUM(seconds) DESC LIMIT 8`)
	if err != nil {
		return stats, err
	}
	defer rows.Close()
	for rows.Next() {
		var book BookReading
		if err := rows.Scan(&book.BookID, &book.Seconds); err != nil {
			return stats, err
		}
		stats.Books = append(stats.Books, book)
	}
	return stats, rows.Err()
}

type rowScanner interface {
	Scan(...any) error
}

func scanProgress(row rowScanner) (Progress, error) {
	var progress Progress
	var updatedAt string
	if err := row.Scan(&progress.BookID, &progress.Position, &progress.Locator, &updatedAt, &progress.DeviceID); err != nil {
		return Progress{}, err
	}
	parsed, err := time.Parse(time.RFC3339Nano, updatedAt)
	if err != nil {
		// Compatibility with rows written by the initial prototype.
		parsed, err = time.Parse("2006-01-02 15:04:05.999999999 -0700 MST", updatedAt)
	}
	if err != nil {
		return Progress{}, fmt.Errorf("parse progress timestamp: %w", err)
	}
	progress.UpdatedAt = parsed
	return progress, nil
}

func scanAnnotation(row rowScanner) (Annotation, error) {
	var annotation Annotation
	var createdAt, updatedAt string
	if err := row.Scan(&annotation.ID, &annotation.BookID, &annotation.Kind, &annotation.Locator, &annotation.Text, &annotation.Note, &annotation.Color, &createdAt, &updatedAt, &annotation.DeviceID); err != nil {
		return Annotation{}, err
	}
	var err error
	annotation.CreatedAt, err = time.Parse(time.RFC3339Nano, createdAt)
	if err != nil {
		return Annotation{}, fmt.Errorf("parse annotation creation timestamp: %w", err)
	}
	annotation.UpdatedAt, err = time.Parse(time.RFC3339Nano, updatedAt)
	if err != nil {
		return Annotation{}, fmt.Errorf("parse annotation update timestamp: %w", err)
	}
	return annotation, nil
}
