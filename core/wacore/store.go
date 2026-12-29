package wacore

import (
	"context"
	"database/sql"
	"errors"
	"time"

	_ "github.com/mattn/go-sqlite3"
	"google.golang.org/protobuf/proto"

	"go.mau.fi/whatsmeow/proto/waCommon"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
)

// WhatsApp has no server that can be asked for an old message. Replying, reacting, read receipts and downloading
// need details of the original, so this table keeps them next to whatsmeow's own tables.
const schema = `
CREATE TABLE IF NOT EXISTS unfeed_messages (
	id TEXT PRIMARY KEY, conversation TEXT NOT NULL, chat TEXT NOT NULL, sender TEXT NOT NULL,
	from_me INTEGER NOT NULL, ts INTEGER NOT NULL, unread INTEGER NOT NULL, expires INTEGER NOT NULL, raw BLOB NOT NULL
);
CREATE INDEX IF NOT EXISTS unfeed_messages_conversation ON unfeed_messages (conversation, ts);
CREATE TABLE IF NOT EXISTS unfeed_chats (id TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '', timer INTEGER NOT NULL DEFAULT 0);
`

type stored struct {
	ID           string
	Conversation string
	Chat, Sender types.JID // as WhatsApp addressed them, which may be a phone number or a hidden ID
	FromMe       bool
	TS           int64 // milliseconds
	Unread       bool
	Expires      int64
	Raw          *waE2E.Message
}

func (s *stored) key() *waCommon.MessageKey {
	k := &waCommon.MessageKey{RemoteJID: proto.String(s.Chat.String()), FromMe: proto.Bool(s.FromMe), ID: proto.String(s.ID)}
	if s.Chat.Server == types.GroupServer && !s.FromMe {
		k.Participant = proto.String(s.Sender.String())
	}
	return k
}

type messageStore struct{ db *sql.DB }

func openStore(path string) (*messageStore, error) {
	db, err := sql.Open("sqlite3", "file:"+path+"?_foreign_keys=on&_journal_mode=WAL&_busy_timeout=10000&_txlock=immediate")
	if err != nil {
		return nil, err
	}
	if _, err = db.Exec(schema); err != nil {
		_ = db.Close()
		return nil, err
	}
	return &messageStore{db}, nil
}

const columns = "id, conversation, chat, sender, from_me, ts, unread, expires, raw"

func scan(row interface{ Scan(...any) error }) (*stored, error) {
	var s stored
	var chat, sender string
	var raw []byte
	if err := row.Scan(&s.ID, &s.Conversation, &chat, &sender, &s.FromMe, &s.TS, &s.Unread, &s.Expires, &raw); err != nil {
		return nil, err
	}
	s.Chat, _ = types.ParseJID(chat)
	s.Sender, _ = types.ParseJID(sender)
	s.Raw = &waE2E.Message{}
	return &s, proto.Unmarshal(raw, s.Raw)
}

// get returns nil when the message isn't known.
func (m *messageStore) get(ctx context.Context, id string) (*stored, error) {
	s, err := scan(m.db.QueryRowContext(ctx, "SELECT "+columns+" FROM unfeed_messages WHERE id = ?", id))
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	return s, err
}

// put saves a message. WhatsApp's times are whole seconds, so messages of the same second get a few milliseconds
// added to stay in order. Saving a message again keeps its time.
func (m *messageStore) put(ctx context.Context, s *stored) error {
	raw, err := proto.Marshal(s.Raw)
	if err != nil {
		return err
	}
	tx, err := m.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var old int64
	err = tx.QueryRowContext(ctx, "SELECT ts FROM unfeed_messages WHERE id = ?", s.ID).Scan(&old)
	if err == nil {
		s.TS = old
	} else if errors.Is(err, sql.ErrNoRows) {
		var last sql.NullInt64
		if err = tx.QueryRowContext(ctx, "SELECT MAX(ts) FROM unfeed_messages WHERE conversation = ? AND ts >= ? AND ts < ?", s.Conversation, s.TS, s.TS+999).Scan(&last); err != nil {
			return err
		}
		if last.Valid {
			s.TS = last.Int64 + 1
		}
	} else {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO unfeed_messages (`+columns+`) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (id) DO UPDATE SET raw = excluded.raw, expires = excluded.expires`,
		s.ID, s.Conversation, s.Chat.String(), s.Sender.String(), s.FromMe, s.TS, s.Unread, s.Expires, raw)
	if err != nil {
		return err
	}
	return tx.Commit()
}

func (m *messageStore) list(ctx context.Context, where string, args ...any) ([]*stored, error) {
	rows, err := m.db.QueryContext(ctx, "SELECT "+columns+" FROM unfeed_messages WHERE "+where, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*stored
	for rows.Next() {
		s, err := scan(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, s)
	}
	return out, rows.Err()
}

func (m *messageStore) exec(ctx context.Context, query string, args ...any) error {
	_, err := m.db.ExecContext(ctx, query, args...)
	return err
}

func (m *messageStore) markRead(ctx context.Context, conversation string, until int64) error {
	return m.exec(ctx, "UPDATE unfeed_messages SET unread = 0 WHERE conversation = ? AND ts <= ? AND unread = 1", conversation, until)
}

func (m *messageStore) forgetExpired(ctx context.Context) error {
	return m.exec(ctx, "DELETE FROM unfeed_messages WHERE expires > 0 AND expires < ?", time.Now().UnixMilli())
}

func (m *messageStore) chat(ctx context.Context, id string) (name string, timer uint32) {
	_ = m.db.QueryRowContext(ctx, "SELECT name, timer FROM unfeed_chats WHERE id = ?", id).Scan(&name, &timer)
	return
}

func (m *messageStore) setName(ctx context.Context, id, name string) error {
	return m.exec(ctx, "INSERT INTO unfeed_chats (id, name) VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET name = excluded.name", id, name)
}

func (m *messageStore) setTimer(ctx context.Context, id string, timer uint32) error {
	return m.exec(ctx, "INSERT INTO unfeed_chats (id, timer) VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET timer = excluded.timer", id, timer)
}
