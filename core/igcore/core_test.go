package igcore

import (
	"encoding/json"
	"errors"
	"strings"
	"testing"

	"go.mau.fi/mautrix-meta/pkg/instameow/slidetypes"
	"go.mau.fi/mautrix-meta/pkg/messagix/httpclient"
)

func parse(t *testing.T, content string) *Message {
	t.Helper()
	var m slidetypes.Message
	raw := `{"id":"mid.1","sender_fbid":"7","offline_threading_id":"99","timestamp_ms":"1700000000000","text_body":"","content":` + content + `}`
	if err := json.Unmarshal([]byte(raw), &m); err != nil {
		t.Fatal(err)
	}
	return convertMessage(&m, "c1")
}

func TestText(t *testing.T) {
	m := parse(t, `{"__typename":"SlideMessageText","text_body":"salut 👋"}`)
	if m.Kind != "text" || m.Text != "salut 👋" || m.SenderID != "7" || m.OTID != "99" || m.Timestamp != 1700000000000 || m.ConversationID != "c1" {
		t.Fatalf("%+v", m)
	}
}

func TestVoice(t *testing.T) {
	m := parse(t, `{"__typename":"SlideMessageAudiosContent","audio_attachments":[{"attachment_fbid":"5","waveform_data":[0.5,"0.25",1],"playable_duration_ms":32000,"attachment_cdn_url":"https://cdn/x.mp4"}]}`)
	if len(m.Attachments) != 1 || m.Attachments[0].Kind != "audio" || m.Attachments[0].DurationMS != 32000 || len(m.Attachments[0].Waveform) != 3 {
		t.Fatalf("%+v", m)
	}
}

func TestViewOnceIsNotExposed(t *testing.T) {
	m := parse(t, `{"__typename":"SlideMessageRavenImageContent","view_mode":0,"attachment":{"attachment_cdn_url":"https://cdn/secret.jpg"}}`)
	if data, _ := json.Marshal(m); m.Kind != "viewonce" || strings.Contains(string(data), "secret") {
		t.Fatalf("%s", data)
	}
}

func TestShares(t *testing.T) {
	for _, c := range []struct{ url, decoration, kind, media string }{
		{"https://www.instagram.com/reel/C0de_-1/?id=1", "", "reel", "42"},
		{"https://www.instagram.com/p/C0de/", "REEL", "reel", "42"},
		{"https://www.instagram.com/p/C0de/", "", "post", "42"},
		{"https://www.instagram.com/someone/reel/C0de/", "", "reel", "42"},
		{"https://www.instagram.com/stories/friend/123456/?reel_id=9", "", "story", "123456"},
		{"https://www.instagram.com/friend/", "", "profile", ""},
		{"https://l.instagram.com/?u=https%3A%2F%2Fexample.com%2Fa&e=tracker", "", "link", ""},
		{"https://notinstagram.com/reel/abc/", "", "link", ""},
	} {
		s := convertShare(&slidetypes.XMAContent{TargetURL: c.url, TargetID: "42", PreviewImage: &slidetypes.XMAPreviewImage{URL: "p", PreviewImageDecorationType: c.decoration}})
		if s.Kind != c.kind || s.MediaID != c.media || strings.Contains(s.URL, "tracker") {
			t.Errorf("%s: %+v", c.url, s)
		}
	}
	if s := convertShare(&slidetypes.XMAContent{TargetURL: "javascript:alert(1)"}); s.URL != "" {
		t.Error("unsafe link kept")
	}
	if !strings.Contains(InspectLink("https://evil.com/?https://www.instagram.com/reel/x"), `"kind":"link"`) {
		t.Error("foreign link treated as Instagram")
	}
}

func TestShortcode(t *testing.T) {
	// B is 1 and A is 0 in this alphabet, so BA is 64.
	if v, ok := mediaIDFromShortcode("BA"); !ok || v != "64" {
		t.Fatal(v)
	}
	if v, ok := mediaIDFromShortcode("CuZ7YsTNwAB"); !ok || len(v) != 19 {
		t.Fatal(v)
	}
	long, _ := mediaIDFromShortcode("CuZ7YsTNwABextra-private-part")
	if short, _ := mediaIDFromShortcode("CuZ7YsTNwAB"); long != short {
		t.Fatal(long)
	}
	if _, ok := mediaIDFromShortcode("a/b"); ok {
		t.Fatal("accepted")
	}
}

func TestUnread(t *testing.T) {
	raw := `{"id":"c1","thread_key":"5","users":[{"id":"1","interop_messaging_user_fbid":"7","username":"alex","latest_reel_media":1700,"reel_media_seen_timestamp":null}],
	"slide_read_receipts":[{"participant_fbid":"3","watermark_timestamp_ms":"150"}],"last_activity_timestamp_ms":"300",
	"slide_messages":{"edges":[
	{"node":{"id":"a","sender_fbid":"7","timestamp_ms":"300","content":{"__typename":"SlideMessageText","text_body":"x"}}},
	{"node":{"id":"b","sender_fbid":"3","timestamp_ms":"200","content":{"__typename":"SlideMessageText","text_body":"mine"}}},
	{"node":{"id":"c","sender_fbid":"7","timestamp_ms":"100","content":{"__typename":"SlideMessageText","text_body":"old"}}}],"page_info":{"end_cursor":"z","has_next_page":true}}}`
	var th slidetypes.ThreadInfo
	if err := json.Unmarshal([]byte(raw), &th); err != nil {
		t.Fatal(err)
	}
	c := convertConversation(&th, 3)
	if c.Unread != 1 || !c.HasOlder || c.Cursor != "z" || c.Group || c.Users[0].StoryAt != 1700 {
		t.Fatalf("%+v", c)
	}
}

type recorder struct{ events []string }

func (r *recorder) OnEvent(e string) error { r.events = append(r.events, e); return nil }

const fakeSession = `{"cookies":{"sessionid":"SECRETSESSION","csrftoken":"SECRETCSRF","ds_user_id":"1234"}}`

func TestDeltaEvents(t *testing.T) {
	r := &recorder{}
	c, err := NewClient(fakeSession, r)
	if err != nil {
		t.Fatal(err)
	}
	for _, raw := range []string{
		`{"__typename":"SlideUQPPNewMessage","thread_fbid":"","message":{"id":"m","thread_fbid":"c9","sender_fbid":"7","timestamp_ms":"5","content":{"__typename":"SlideMessageText","text_body":"hi"}}}`,
		`{"__typename":"SlideUQPPCreateReaction","thread_fbid":"c9","message_id":"m","reaction":{"reaction":"❤","sender_fbid":"7"}}`,
		`{"__typename":"SlideUQPPDeleteMessage","thread_fbid":"c9","message_id":"m"}`,
		`{"__typename":"SomethingNew","thread_fbid":"c9"}`,
	} {
		var d slidetypes.Delta
		if err = json.Unmarshal([]byte(raw), &d); err != nil {
			t.Fatal(err)
		} else if err = c.handle(t.Context(), &d); err != nil {
			t.Fatal(err)
		}
	}
	if len(r.events) != 3 {
		t.Fatal(r.events)
	}
	for i, want := range []string{`"type":"message"`, `"type":"reaction"`, `"type":"delete"`} {
		if !strings.Contains(r.events[i], want) || !strings.Contains(r.events[i], `"conversationId":"c9"`) {
			t.Error(r.events[i])
		}
	}
}

func TestSessionRoundTrip(t *testing.T) {
	r := &recorder{}
	c, err := NewClient(fakeSession, r)
	if err != nil {
		t.Fatal(err)
	}
	c.saveSession()
	var evt struct{ Session json.RawMessage }
	if err = json.Unmarshal([]byte(r.events[0]), &evt); err != nil {
		t.Fatal(err)
	}
	if _, err = NewClient(string(evt.Session), r); err != nil {
		t.Fatal(err)
	}
	if _, err = NewClient(`{"cookies":{"csrftoken":"x"}}`, r); err == nil {
		t.Fatal("incomplete login accepted")
	}
	if _, err = NewClient(`{"cookies":{"sessionid":"SECRETSESSION"`, r); err == nil || strings.Contains(err.Error(), "SECRET") {
		t.Fatal(err)
	}
}

func TestLogHidesPrivateData(t *testing.T) {
	c, _ := NewClient(fakeSession, &recorder{})
	c.cli.GetLogger().Warn().Str("text_body", "a private message").Str("cookie", "SECRETSESSION").
		Err(errors.New(`Get "https://www.instagram.com/direct/t/123?sessionid=SECRETSESSION": sessionid=SECRETSESSION; timeout`)).Msg("Request failed")
	out := c.Diagnostics()
	if !strings.Contains(out, "Request failed") || !strings.Contains(out, "timeout") {
		t.Fatal(out)
	}
	for _, bad := range []string{"SECRET", "private message", "/direct/t/123"} {
		if strings.Contains(out, bad) {
			t.Errorf("log contains %q: %s", bad, out)
		}
	}
}

func TestErrorCodes(t *testing.T) {
	for err, want := range map[error]string{
		httpclient.ErrChallengeRequired: "challenge", httpclient.ErrTokenInvalidated: "logged_out",
		httpclient.ErrRateLimited: "rate_limited", errors.New("dial tcp"): "network",
	} {
		if got, _ := describe(err); got != want {
			t.Errorf("%v: got %s, want %s", err, got, want)
		}
	}
}
