package wacore

import (
	"bytes"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"google.golang.org/protobuf/proto"

	"go.mau.fi/whatsmeow/proto/waAdv"
	"go.mau.fi/whatsmeow/proto/waCommon"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/proto/waHistorySync"
	"go.mau.fi/whatsmeow/proto/waWeb"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"

	"github.com/hui3412/unfeed/core/igcore"
)

type recorder struct {
	events []map[string]any
	fail   bool
}

func (r *recorder) OnEvent(e string) error {
	if r.fail {
		return errors.New("disk full")
	}
	var v map[string]any
	_ = json.Unmarshal([]byte(e), &v)
	r.events = append(r.events, v)
	return nil
}

func (r *recorder) last(t *testing.T, kind string) map[string]any {
	t.Helper()
	if len(r.events) == 0 || r.events[len(r.events)-1]["type"] != kind {
		t.Fatalf("expected %s last, got %v", kind, r.events)
	}
	return r.events[len(r.events)-1]
}

var (
	own    = types.NewJID("15550001111", types.DefaultUserServer)
	ownLID = types.NewJID("900", types.HiddenUserServer)
	ana    = types.NewJID("15550002222", types.DefaultUserServer)
	anaLID = types.NewJID("901", types.HiddenUserServer)
	group  = types.NewJID("1203630", types.GroupServer)
)

func linked(t *testing.T) (*Client, *recorder) {
	t.Helper()
	r := &recorder{}
	c, err := NewClient(filepath.Join(t.TempDir(), "wa.db"), r)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.Disconnect)
	if c.Linked() || c.ownID() != "" {
		t.Fatal("a new database can't be linked")
	}
	id := own
	id.Device = 5
	c.cli.Store.ID, c.cli.Store.LID = &id, ownLID
	c.cli.Store.Account = &waAdv.ADVSignedDeviceIdentity{Details: []byte{1}, AccountSignature: make([]byte, 64), AccountSignatureKey: make([]byte, 32), DeviceSignature: make([]byte, 64)}
	if err = c.container.PutDevice(c.ctx, c.cli.Store); err != nil {
		t.Fatal(err)
	}
	_ = c.cli.Store.LIDs.PutLIDMapping(c.ctx, anaLID, ana)
	_ = c.cli.Store.Contacts.PutContactName(c.ctx, ana, "Ana", "Ana Lima")
	return c, r
}

func incoming(id string, chat, sender types.JID, m *waE2E.Message) *events.Message {
	e := &events.Message{RawMessage: m, Info: types.MessageInfo{ID: id, Timestamp: time.Now().Truncate(time.Second),
		MessageSource: types.MessageSource{Chat: chat, Sender: sender, IsGroup: chat.Server == types.GroupServer, IsFromMe: sender.User == own.User || sender.User == ownLID.User}}}
	return e.UnwrapRaw()
}

func text(s string) *waE2E.Message { return &waE2E.Message{Conversation: &s} }

func message(t *testing.T, e map[string]any) map[string]any {
	t.Helper()
	return e["message"].(map[string]any)
}

func TestHiddenIDsBecomeOneConversation(t *testing.T) {
	c, r := linked(t)
	c.handle(incoming("A", ana, ana, text("one")))
	first := message(t, r.last(t, "message"))
	c.handle(incoming("B", anaLID, anaLID, text("two")))
	second := message(t, r.last(t, "message"))
	if first["conversationId"] != ana.String() || second["conversationId"] != ana.String() || second["senderId"] != ana.String() {
		t.Fatalf("%v %v", first, second)
	}
	if second["timestamp"].(float64) < first["timestamp"].(float64) {
		t.Fatal("wrong order")
	}
	c.handle(incoming("C", anaLID, ownLID, text("mine")))
	if m := message(t, r.last(t, "message")); m["senderId"] != own.String() || m["conversationId"] != ana.String() {
		t.Fatal(m)
	}
}

func TestSameSecondKeepsOrder(t *testing.T) {
	c, r := linked(t)
	now := time.Now().Truncate(time.Second)
	var last float64
	for _, id := range []string{"Z", "M", "A"} {
		e := incoming(id, ana, ana, text(id))
		e.Info.Timestamp = now
		c.handle(e)
		ts := message(t, r.last(t, "message"))["timestamp"].(float64)
		if ts <= last {
			t.Fatal("not later than the one before")
		}
		last = ts
	}
	e := incoming("Z", ana, ana, text("Z")) // again
	e.Info.Timestamp = now
	c.handle(e)
	if ts := message(t, r.last(t, "message"))["timestamp"].(float64); ts != float64(now.UnixMilli()) {
		t.Fatal("the time changed")
	}
}

func TestUnsavedMessagesAreNotAcknowledged(t *testing.T) {
	c, r := linked(t)
	r.fail = true
	if c.handle(incoming("A", ana, ana, text("hi"))) {
		t.Fatal("WhatsApp would forget this message")
	}
}

func TestOnlyConversations(t *testing.T) {
	c, r := linked(t)
	c.handle(incoming("A", types.StatusBroadcastJID, ana, text("status")))
	c.handle(incoming("B", types.NewJID("1", types.NewsletterServer), ana, text("channel")))
	c.handle(incoming("C", ana, ana, &waE2E.Message{SenderKeyDistributionMessage: &waE2E.SenderKeyDistributionMessage{}}))
	if len(r.events) != 0 {
		t.Fatal(r.events)
	}
}

func TestViewOnceIsNeverOpened(t *testing.T) {
	c, r := linked(t)
	photo := &waE2E.Message{ImageMessage: &waE2E.ImageMessage{DirectPath: proto.String("/x"), MediaKey: []byte("k")}}
	c.handle(incoming("A", ana, ana, &waE2E.Message{ViewOnceMessageV2: &waE2E.FutureProofMessage{Message: photo}}))
	m := message(t, r.last(t, "message"))
	if m["kind"] != "viewonce" || m["attachments"] != nil {
		t.Fatal(m)
	}
	if err := c.Download("A", filepath.Join(t.TempDir(), "x")); err == nil || !strings.HasPrefix(err.Error(), "not_found") {
		t.Fatal(err)
	}
}

func TestRepliesAndVoice(t *testing.T) {
	c, r := linked(t)
	voice := &waE2E.AudioMessage{Seconds: proto.Uint32(7), PTT: proto.Bool(true), Waveform: []byte{0, 50, 100}, ContextInfo: &waE2E.ContextInfo{
		StanzaID: proto.String("Q"), Participant: proto.String(anaLID.String()), QuotedMessage: text("question?")}}
	c.handle(incoming("V", group, anaLID, &waE2E.Message{AudioMessage: voice}))
	m := message(t, r.last(t, "message"))
	a, reply := m["attachments"].([]any)[0].(map[string]any), m["reply"].(map[string]any)
	if a["kind"] != "audio" || a["url"] != "wa:V" || a["durationMs"] != 7000.0 || a["waveform"].([]any)[1] != 0.5 {
		t.Fatal(a)
	}
	if reply["id"] != "Q" || reply["senderId"] != ana.String() || reply["text"] != "question?" {
		t.Fatal(reply)
	}
	if info := c.contextFor(c.ctx, group.String(), "V"); info.GetStanzaID() != "V" || info.GetParticipant() != anaLID.String() || info.GetQuotedMessage().GetAudioMessage().GetContextInfo().GetQuotedMessage() != nil {
		t.Fatal(info)
	}
}

func change(kind waE2E.ProtocolMessage_Type, id string, edited *waE2E.Message) *waE2E.Message {
	return &waE2E.Message{ProtocolMessage: &waE2E.ProtocolMessage{Type: &kind, Key: &waCommon.MessageKey{ID: &id}, EditedMessage: edited}}
}

func TestOnlyTheSenderCanEditAndDelete(t *testing.T) {
	c, r := linked(t)
	eve := types.NewJID("15550003333", types.DefaultUserServer)
	c.handle(incoming("A", group, ana, text("original")))
	count := len(r.events)
	c.handle(incoming("E1", group, eve, change(waE2E.ProtocolMessage_MESSAGE_EDIT, "A", text("forged"))))
	c.handle(incoming("E2", eve, eve, change(waE2E.ProtocolMessage_REVOKE, "A", nil)))
	if len(r.events) != count {
		t.Fatal(r.events[count:])
	}
	c.handle(incoming("E3", group, anaLID, change(waE2E.ProtocolMessage_MESSAGE_EDIT, "A", text("better"))))
	if e := r.last(t, "edit"); e["messageId"] != "A" || e["text"] != "better" {
		t.Fatal(e)
	}
	c.handle(incoming("E4", group, ana, change(waE2E.ProtocolMessage_REVOKE, "A", nil)))
	if e := r.last(t, "delete"); e["messageId"] != "A" {
		t.Fatal(e)
	}
	if s, _ := c.messages.get(c.ctx, "A"); s != nil {
		t.Fatal("still stored")
	}
}

func TestReactionsAndReceipts(t *testing.T) {
	c, r := linked(t)
	c.handle(incoming("A", ana, ana, text("hi")))
	c.handle(incoming("R", ana, own, &waE2E.Message{ReactionMessage: &waE2E.ReactionMessage{Key: &waCommon.MessageKey{ID: proto.String("A")}, Text: proto.String("❤️")}}))
	if e := r.last(t, "reaction"); e["messageId"] != "A" || e["senderId"] != own.String() || e["emoji"] != "❤️" {
		t.Fatal(e)
	}
	unread := func() int {
		l, err := c.messages.list(c.ctx, "unread = 1")
		if err != nil {
			t.Fatal(err)
		}
		return len(l)
	}
	if unread() != 1 {
		t.Fatal("should be unread")
	}
	c.handle(&events.Receipt{MessageSource: types.MessageSource{Chat: ana, Sender: ana}, Timestamp: time.Now(), Type: types.ReceiptTypeRead})
	if e := r.last(t, "read"); e["userId"] != ana.String() || unread() != 1 {
		t.Fatal(e)
	}
	c.handle(&events.Receipt{MessageSource: types.MessageSource{Chat: ana, Sender: own, IsFromMe: true}, Timestamp: time.Now(), Type: types.ReceiptTypeRead})
	if e := r.last(t, "read"); e["userId"] != own.String() || unread() != 0 {
		t.Fatal(e)
	}
}

func TestDisappearingMessages(t *testing.T) {
	c, r := linked(t)
	body := func() *waE2E.Message {
		return &waE2E.Message{EphemeralMessage: &waE2E.FutureProofMessage{Message: &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
			Text: proto.String("soon gone"), ContextInfo: &waE2E.ContextInfo{Expiration: proto.Uint32(86400)}}}}}
	}
	c.handle(incoming("A", ana, ana, body()))
	m := message(t, r.last(t, "message"))
	if m["expiresAt"].(float64)-m["timestamp"].(float64) != 86400_000 {
		t.Fatal(m)
	}
	if info := c.contextFor(c.ctx, ana.String(), ""); info.GetExpiration() != 86400 {
		t.Fatal("answers must disappear too")
	}
	count, old := len(r.events), incoming("B", ana, ana, body())
	old.Info.Timestamp = time.Now().Add(-48 * time.Hour)
	c.handle(old)
	if len(r.events) != count {
		t.Fatal("it was already gone")
	}
}

func TestHistory(t *testing.T) {
	c, r := linked(t)
	ts := uint64(time.Now().Add(-time.Hour).Unix())
	web := func(id, body string, mine bool, at uint64) *waHistorySync.HistorySyncMsg {
		return &waHistorySync.HistorySyncMsg{Message: &waWeb.WebMessageInfo{Key: &waCommon.MessageKey{ID: &id, FromMe: &mine, RemoteJID: proto.String(anaLID.String())}, Message: text(body), MessageTimestamp: &at}}
	}
	latest := web("3", "third", false, ts+5)
	latest.Message.Reactions = []*waWeb.Reaction{{Key: &waCommon.MessageKey{FromMe: proto.Bool(true)}, Text: proto.String("👍")}}
	c.handle(&events.HistorySync{Data: &waHistorySync.HistorySync{Conversations: []*waHistorySync.Conversation{
		{ID: proto.String(anaLID.String()), PnJID: proto.String(ana.String()), UnreadCount: proto.Uint32(1), ConversationTimestamp: proto.Uint64(ts + 5),
			Messages: []*waHistorySync.HistorySyncMsg{latest, web("2", "second", true, ts), web("1", "first", false, ts)}},
		{ID: proto.String("status@broadcast"), ConversationTimestamp: proto.Uint64(ts)},
	}}})
	conv := r.last(t, "history")["conversation"].(map[string]any)
	list := conv["messages"].([]any)
	if len(r.events) != 1 || conv["id"] != ana.String() || conv["partial"] != true || conv["unread"] != 1.0 || len(list) != 3 {
		t.Fatal(conv)
	}
	a, b, last := list[0].(map[string]any), list[1].(map[string]any), list[2].(map[string]any)
	if a["text"] != "first" || b["senderId"] != own.String() || b["timestamp"].(float64) <= a["timestamp"].(float64) {
		t.Fatal(list)
	}
	if re := last["reactions"].([]any)[0].(map[string]any); re["senderId"] != own.String() || re["emoji"] != "👍" {
		t.Fatal(last)
	}
	if name := conv["users"].([]any)[0].(map[string]any)["name"]; name != "Ana Lima" {
		t.Fatal(name)
	}
	unread, _ := c.messages.list(c.ctx, "unread = 1")
	if len(unread) != 1 || unread[0].ID != "3" {
		t.Fatal("only the newest is unread")
	}
}

func TestSearchPeople(t *testing.T) {
	c, _ := linked(t)
	raw, err := c.SearchPeople("lima")
	var users []igcore.User
	if err != nil || json.Unmarshal([]byte(raw), &users) != nil || len(users) != 1 || users[0].Username != "+15550002222" {
		t.Fatal(raw, err)
	}
}

func TestEveryMessageShapeIsSafe(t *testing.T) {
	// Goes through all message types with empty contents: nothing may crash.
	c, _ := linked(t)
	fields := (&waE2E.Message{}).ProtoReflect().Descriptor().Fields()
	for i := range fields.Len() {
		f := fields.Get(i)
		if f.Message() == nil || f.IsList() || f.IsMap() {
			continue
		}
		m := &waE2E.Message{}
		m.ProtoReflect().Set(f, m.ProtoReflect().NewField(f))
		if !c.handle(incoming("shape-"+string(f.Name()), ana, ana, m)) {
			t.Error(f.Name())
		}
	}
	if strings.Contains(c.Diagnostics(), "panic") {
		t.Fatal(c.Diagnostics())
	}
}

func TestPhotosAndWaveform(t *testing.T) {
	var buf bytes.Buffer
	_ = jpeg.Encode(&buf, image.NewRGBA(image.Rect(0, 0, 400, 200)), nil)
	w, h, small := thumbnail(buf.Bytes())
	cfg, err := jpeg.DecodeConfig(bytes.NewReader(small))
	if err != nil || w != 400 || h != 200 || cfg.Width != 72 || cfg.Height != 36 {
		t.Fatal(w, h, cfg, err)
	}
	if v := waveform("[0, 1]"); len(v) != 64 || v[0] != 0 || v[63] != 100 {
		t.Fatal(v)
	}
}

func TestLogHasNoNumbers(t *testing.T) {
	c, _ := linked(t)
	logger{c.log, "client"}.Warnf("failed for %s", ana)
	if s := c.Diagnostics(); strings.Contains(s, ana.User) || !strings.Contains(s, "failed for") {
		t.Fatal(s)
	}
}
