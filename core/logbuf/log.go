// Package logbuf keeps a short technical log in memory, without private data.
package logbuf

import (
	"encoding/json"
	"regexp"
	"strings"
	"sync"
	"time"
)

const maxLogLines = 300

// Buffer keeps the last log lines in memory for the "Connection log" screen. Nothing is written to disk or logcat.
// It works from an allow list: fields it doesn't know are dropped, because they could hold private data.
type Buffer struct {
	lock  sync.Mutex
	lines []string
}

var safeFields = map[string]bool{
	"level": true, "time": true, "message": true, "error": true, "component": true, "status_code": true, "duration": true,
	"attempt": true, "where": true, "panic": true, "graphql_method": true, "error_code": true, "error_summary": true,
	"connection_num": true, "retry_in": true, "method": true, "delta_type": true, "module": true, "doc_id": true,
}

var (
	urlRE    = regexp.MustCompile(`(?i)\b(?:https?|wss?)://[^\s"'<>]+`)
	tokenRE  = regexp.MustCompile(`[A-Za-z0-9_%:.\-]{24,}`)
	quotedRE = regexp.MustCompile(`(?i)(sessionid|csrftoken|ds_user_id|fb_dtsg|lsd|datr|authorization|cookie)["']?\s*[=:]\s*[^\s;,}]+`)
)

func New() *Buffer { return &Buffer{} }

func (l *Buffer) Scrub(s string) string {
	s = quotedRE.ReplaceAllString(s, "$1=[hidden]")
	s = urlRE.ReplaceAllStringFunc(s, func(u string) string {
		if i := strings.IndexAny(u, "?#"); i >= 0 {
			u = u[:i]
		}
		parts := strings.SplitN(u, "/", 4) // scheme, "", host, path
		if len(parts) < 3 {
			return "[link]"
		}
		return "[link to " + strings.ReplaceAll(parts[2], ".", "·") + "]"
	})
	s = tokenRE.ReplaceAllString(s, "[hidden]")
	if len(s) > 600 {
		s = s[:600] + "…"
	}
	return s
}

func (l *Buffer) Write(p []byte) (int, error) {
	var raw map[string]any
	if json.Unmarshal(p, &raw) != nil {
		return len(p), nil
	}
	var sb strings.Builder
	text := func(key string) string {
		v, ok := raw[key]
		if !ok || !safeFields[key] {
			return ""
		}
		if s, ok := v.(string); ok {
			return numberRE.ReplaceAllString(l.Scrub(s), "[number]")
		}
		b, _ := json.Marshal(v)
		return l.Scrub(string(b))
	}
	when, _ := raw["time"].(string)
	level, _ := raw["level"].(string)
	sb.WriteString(when + " " + level + " " + text("message"))
	for _, k := range []string{"component", "where", "graphql_method", "method", "status_code", "error_code", "error_summary", "delta_type", "attempt", "connection_num", "retry_in", "duration", "error", "panic"} {
		if v := text(k); v != "" {
			sb.WriteString(" " + k + "=" + v)
		}
	}
	l.add(sb.String())
	return len(p), nil
}

func (l *Buffer) add(line string) {
	l.lock.Lock()
	defer l.lock.Unlock()
	l.lines = append(l.lines, line)
	if len(l.lines) > maxLogLines {
		l.lines = append([]string(nil), l.lines[len(l.lines)-maxLogLines:]...)
	}
}

var numberRE = regexp.MustCompile(`\d{5,}`)

// Text adds a free-form line. Long numbers go too, because they can be phone numbers.
func (l *Buffer) Text(level, text string) {
	l.add(time.Now().UTC().Format(time.RFC3339) + " " + level + " " + numberRE.ReplaceAllString(l.Scrub(text), "[number]"))
}

func (l *Buffer) String() string {
	l.lock.Lock()
	defer l.lock.Unlock()
	return strings.Join(l.lines, "\n")
}
