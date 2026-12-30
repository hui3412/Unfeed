// Package wacore runs the whatsmeow WhatsApp client inside the phone app, as one of the account's linked devices.
//
// There is no server in between. Like igcore, everything structured is JSON, in the same form.
package wacore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"path"
	"runtime"
	"strings"
	"sync"
	"time"

	"google.golang.org/protobuf/proto"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waCompanionReg"
	"go.mau.fi/whatsmeow/store"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	waLog "go.mau.fi/whatsmeow/util/log"

	"github.com/hui3412/unfeed/core/igcore"
	"github.com/hui3412/unfeed/core/logbuf"
)

// Listener receives events as JSON: {"type": "...", ...}. Calls come one at a time.
// Returning an error for a message makes WhatsApp send it again later.
type Listener interface {
	OnEvent(event string) error
}

const requestTimeout = 60 * time.Second

func init() {
	store.DeviceProps.Os = proto.String("Unfeed") // the name in WhatsApp's list of linked devices
	store.DeviceProps.PlatformType = waCompanionReg.DeviceProps_DESKTOP.Enum()
}

type logger struct {
	log    *logbuf.Buffer
	module string
}

func (l logger) Errorf(m string, a ...any)    { l.log.Text("error", l.module+": "+fmt.Sprintf(m, a...)) }
func (l logger) Warnf(m string, a ...any)     { l.log.Text("warn", l.module+": "+fmt.Sprintf(m, a...)) }
func (l logger) Infof(m string, a ...any)     { l.log.Text("info", l.module+": "+fmt.Sprintf(m, a...)) }
func (l logger) Debugf(string, ...any)        {} // holds message contents
func (l logger) Sub(name string) waLog.Logger { return logger{l.log, name} }

type Client struct {
	cli       *whatsmeow.Client
	container *sqlstore.Container
	messages  *messageStore
	listener  Listener
	log       *logbuf.Buffer
	calls     *calls // nil unless EnableCalls was called
	ctx       context.Context
	cancel    context.CancelFunc

	emitLock sync.Mutex

	lock    sync.Mutex // guards what is below
	stopped bool
	online  bool
	ready   chan struct{} // closed when the server is ready to link
	phone   string
	retries map[string]chan *events.MediaRetry
}

// NewClient opens the database at path. It holds the keys of the linked device, so it must stay in private storage.
func NewClient(path string, listener Listener) (*Client, error) {
	c := &Client{listener: listener, log: logbuf.New(), ready: make(chan struct{}), retries: map[string]chan *events.MediaRetry{}}
	c.ctx, c.cancel = context.WithCancel(context.Background())
	var err error
	if c.messages, err = openStore(path); err != nil {
		return nil, errors.New("file: the WhatsApp storage can't be opened")
	}
	c.container = sqlstore.NewWithDB(c.messages.db, "sqlite3", logger{c.log, "store"})
	device := (*store.Device)(nil)
	if err = c.container.Upgrade(c.ctx); err == nil {
		device, err = c.container.GetFirstDevice(c.ctx)
	}
	if err != nil {
		_ = c.container.Close()
		return nil, errors.New("file: the WhatsApp storage can't be read: " + c.log.Scrub(err.Error()))
	}
	_ = c.messages.forgetExpired(c.ctx)
	c.cli = whatsmeow.NewClient(device, logger{c.log, "client"})
	c.cli.SynchronousAck = true // a message only counts as received once the app has saved it
	c.cli.InitialAutoReconnect = true
	c.cli.AutomaticMessageRerequestFromPhone = true
	c.cli.AddEventHandlerWithSuccessStatus(c.handle)
	return c, nil
}

// Linked is false until the person has entered the code in WhatsApp.
func (c *Client) Linked() bool { return c.cli.Store.ID != nil }

func (c *Client) emit(kind string, fields map[string]any) error {
	if fields == nil {
		fields = map[string]any{}
	}
	fields["type"] = kind
	data, err := json.Marshal(fields)
	if err != nil {
		return err
	}
	c.emitLock.Lock()
	defer c.emitLock.Unlock()
	return c.listener.OnEvent(string(data))
}

func (c *Client) status(state, code, detail string) {
	_ = c.emit("status", map[string]any{"state": state, "error": code, "detail": c.log.Scrub(detail)})
}

// Connect starts the connection and returns at once. Progress arrives as "status" events.
func (c *Client) Connect() {
	c.lock.Lock()
	stopped := c.stopped
	c.lock.Unlock()
	if stopped || c.cli.IsConnected() {
		return
	}
	go func() {
		if c.Linked() {
			c.status("connecting", "", "")
		}
		if err := c.cli.Connect(); err != nil && !errors.Is(err, whatsmeow.ErrAlreadyConnected) && c.ctx.Err() == nil {
			c.status("error", "network", err.Error())
		}
	}()
}

// Disconnect stops everything and closes the database. The client can't be used again.
func (c *Client) Disconnect() {
	c.lock.Lock()
	again := c.stopped
	c.stopped = true
	c.lock.Unlock()
	if again {
		return
	}
	if c.calls != nil {
		c.calls.lock.Lock()
		call := c.calls.current
		c.calls.lock.Unlock()
		if call != nil {
			_ = call.Hangup()
		}
	}
	c.cancel()
	c.cli.Disconnect()
	_ = c.container.Close()
}

// Poke retries the connection at once, for example when the phone is back online.
func (c *Client) Poke() {
	if c.cli.IsConnected() {
		c.cli.ResetConnection()
	} else {
		c.Connect()
	}
}

// SetOnline is called when the app opens or closes. WhatsApp only reports typing to devices that are online.
func (c *Client) SetOnline(online bool) {
	c.lock.Lock()
	c.online = online
	c.lock.Unlock()
	if c.cli.IsLoggedIn() {
		go c.sendPresence()
	}
}

func (c *Client) sendPresence() {
	c.lock.Lock()
	state := types.PresenceUnavailable
	if c.online {
		state = types.PresenceAvailable
	}
	c.lock.Unlock()
	if c.cli.Store.PushName != "" { // not known right after linking
		ctx, cancel := c.request()
		defer cancel()
		_ = c.cli.SendPresence(ctx, state)
	}
}

// RequestCode asks for the 8-character code that the person enters in WhatsApp under Linked devices.
func (c *Client) RequestCode(phone string) (string, error) {
	c.Connect()
	c.lock.Lock()
	ready := c.ready
	c.phone = phone
	c.lock.Unlock()
	select {
	case <-ready:
	case <-time.After(30 * time.Second):
		return "", errors.New("network: WhatsApp doesn't answer")
	case <-c.ctx.Done():
		return "", errors.New("network: stopped")
	}
	return c.pair(phone, true)
}

func (c *Client) pair(phone string, push bool) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	// WhatsApp only accepts the names of common browsers here.
	code, err := c.cli.PairPhone(ctx, phone, push, whatsmeow.PairClientChrome, "Chrome (Linux)")
	if errors.Is(err, whatsmeow.ErrPhoneNumberTooShort) || errors.Is(err, whatsmeow.ErrPhoneNumberIsNotInternational) {
		return "", errors.New("phone: this isn't an international phone number")
	}
	return code, c.apiError(err)
}

func (c *Client) request() (context.Context, context.CancelFunc) {
	return context.WithTimeout(c.ctx, requestTimeout)
}

func (c *Client) apiError(err error) error {
	if err == nil {
		return nil
	}
	code := "network"
	switch {
	case errors.Is(err, whatsmeow.ErrNotLoggedIn):
		code = "logged_out"
	case errors.Is(err, whatsmeow.ErrIQRateOverLimit):
		code = "rate_limited"
	case errors.Is(err, whatsmeow.ErrIQNotFound), errors.Is(err, whatsmeow.ErrIQForbidden), errors.Is(err, whatsmeow.ErrMediaNotAvailableOnPhone):
		code = "not_found"
	case errors.Is(err, whatsmeow.ErrIQNotAcceptable), errors.Is(err, whatsmeow.ErrIQBadRequest), errors.Is(err, whatsmeow.ErrServerReturnedError):
		code = "refused"
	}
	return fmt.Errorf("%s: %s", code, c.log.Scrub(err.Error()))
}

func (c *Client) json(v any, err error) (string, error) {
	if err != nil {
		return "", c.apiError(err)
	}
	data, err := json.Marshal(v)
	return string(data), err
}

// ---------- names and IDs ----------

// norm gives everybody one ID. WhatsApp uses both phone numbers and hidden IDs ("LIDs") for the same person;
// the phone number wins when it's known.
func (c *Client) norm(jid types.JID, alternatives ...types.JID) types.JID {
	jid = jid.ToNonAD()
	if jid.Server != types.HiddenUserServer {
		return jid
	}
	if own := c.cli.Store.GetLID(); jid.User == own.User && c.Linked() {
		return c.cli.Store.ID.ToNonAD()
	}
	for _, a := range alternatives {
		if a.Server == types.DefaultUserServer && a.User != "" {
			return a.ToNonAD()
		}
	}
	if pn, err := c.cli.Store.LIDs.GetPNForLID(c.ctx, jid); err == nil && !pn.IsEmpty() {
		return pn.ToNonAD()
	}
	return jid
}

func (c *Client) ownID() string {
	if id := c.cli.Store.ID; id != nil {
		return id.ToNonAD().String()
	}
	return ""
}

func (c *Client) person(jid types.JID) igcore.User {
	jid = c.norm(jid)
	info, _ := c.cli.Store.Contacts.GetContact(c.ctx, jid)
	if !info.Found && jid.Server == types.DefaultUserServer {
		if lid, err := c.cli.Store.LIDs.GetLIDForPN(c.ctx, jid); err == nil && !lid.IsEmpty() {
			info, _ = c.cli.Store.Contacts.GetContact(c.ctx, lid)
		}
	}
	return userOf(jid, info)
}

func userOf(jid types.JID, info types.ContactInfo) igcore.User {
	u := igcore.User{ID: jid.String(), IGID: jid.String(), Name: firstOf(info.FullName, info.FirstName, info.BusinessName, info.PushName), Avatar: "wa-avatar:" + jid.String()}
	if jid.Server == types.DefaultUserServer {
		u.Username = "+" + jid.User
	} else {
		u.Username = info.RedactedPhone
	}
	return u
}

func (c *Client) me() igcore.User {
	u := c.person(*c.cli.Store.ID)
	u.Name = firstOf(c.cli.Store.PushName, u.Name)
	return u
}

// wanted leaves out everything that isn't a conversation: Status updates, channels, broadcast lists and bots.
func wanted(chat types.JID) bool {
	return chat.Server == types.DefaultUserServer || chat.Server == types.HiddenUserServer || chat.Server == types.GroupServer
}

// ---------- events ----------

func (c *Client) handle(raw any) (ok bool) {
	defer func() {
		if v := recover(); v != nil {
			c.log.Text("error", fmt.Sprintf("panic while handling %T: %v at %s", raw, v, where()))
			ok = true // the same message would only fail again
		}
	}()
	var err error
	switch evt := raw.(type) {
	case *events.QR:
		c.lock.Lock()
		select {
		case <-c.ready:
		default:
			close(c.ready)
		}
		c.lock.Unlock()
	case *events.PairCodeRefresh:
		c.lock.Lock()
		phone := c.phone
		c.lock.Unlock()
		go func() {
			if code, err := c.pair(phone, false); err == nil {
				_ = c.emit("code", map[string]any{"code": code})
			}
		}()
	case *events.PairSuccess:
		err = c.emit("linked", nil)
	case *events.PairError:
		err = c.emit("linkError", map[string]any{"error": "refused", "detail": c.log.Scrub(evt.Error.Error())})
	case *events.PairPasskeyRequest, *events.PairPasskeyError:
		err = c.emit("linkError", map[string]any{"error": "passkey"})
	case *events.Connected:
		_ = c.emit("inbox", map[string]any{"viewer": c.me(), "conversations": []any{}})
		c.status("connected", "", "")
		go c.sendPresence()
	case *events.Disconnected:
		if !c.Linked() {
			c.lock.Lock()
			c.ready = make(chan struct{})
			c.lock.Unlock()
			err = c.emit("linkError", map[string]any{"error": "expired"})
		} else {
			c.status("reconnecting", "", "")
		}
	case *events.KeepAliveTimeout:
		c.status("reconnecting", "", "")
	case *events.KeepAliveRestored:
		c.status("connected", "", "")
	case *events.LoggedOut:
		c.status("error", "logged_out", evt.Reason.String())
	case *events.TemporaryBan:
		c.status("error", "suspended", evt.String())
	case *events.ClientOutdated:
		c.status("error", "outdated", "")
	case *events.StreamReplaced:
		c.status("error", "network", "replaced by another connection")
	case *events.ConnectFailure:
		c.status("error", "network", evt.Reason.String()+" "+evt.Message)
	case *events.HistorySync:
		err = c.handleHistory(evt)
	case *events.Message:
		err = c.handleMessage(evt)
	case *events.UndecryptableMessage:
		if evt.UnavailableType == events.UnavailableTypeViewOnce && wanted(evt.Info.Chat) {
			m := c.header(&evt.Info)
			m.Kind = "viewonce"
			err = c.emit("message", map[string]any{"conversationId": m.ConversationID, "message": m})
		}
	case *events.Receipt:
		err = c.handleReceipt(evt)
	case *events.ChatPresence:
		if wanted(evt.Chat) && !evt.IsFromMe {
			chat := c.conversation(&evt.MessageSource)
			err = c.emit("typing", map[string]any{"threadId": chat.String(), "igid": c.norm(evt.Sender, evt.SenderAlt).String(), "active": evt.State == types.ChatPresenceComposing})
		}
	case *events.PushName:
		err = c.emit("people", map[string]any{"people": []igcore.User{c.person(evt.JID)}})
	case *events.Contact:
		err = c.emit("people", map[string]any{"people": []igcore.User{c.person(evt.JID)}})
	case *events.AppStateSyncComplete:
		err = c.emitPeople()
	case *events.GroupInfo:
		if evt.Name != nil {
			_ = c.messages.setName(c.ctx, evt.JID.String(), evt.Name.Name)
		}
		if evt.Ephemeral != nil {
			_ = c.messages.setTimer(c.ctx, evt.JID.String(), evt.Ephemeral.DisappearingTimer)
		}
		err = c.emit("refresh", map[string]any{"conversationId": evt.JID.String()})
	case *events.JoinedGroup:
		err = c.emit("refresh", map[string]any{"conversationId": evt.JID.String()})
	case *events.Mute:
		until := evt.Action.GetMuteEndTimestamp()
		err = c.emit("conversation", map[string]any{"conversationId": c.norm(evt.JID).String(), "muted": evt.Action.GetMuted() && (until <= 0 || until > time.Now().UnixMilli())})
	case *events.Pin:
		err = c.emit("conversation", map[string]any{"conversationId": c.norm(evt.JID).String(), "pinned": evt.Action.GetPinned()})
	case *events.MarkChatAsRead:
		id := c.norm(evt.JID).String()
		if evt.Action.GetRead() {
			_ = c.messages.markRead(c.ctx, id, evt.Timestamp.UnixMilli())
		}
		err = c.emit("unread", map[string]any{"conversationId": id, "unread": !evt.Action.GetRead()})
	case *events.DeleteForMe:
		_ = c.messages.exec(c.ctx, "DELETE FROM unfeed_messages WHERE id = ?", evt.MessageID)
		err = c.emit("delete", map[string]any{"messageId": evt.MessageID})
	case *events.DeleteChat:
		id := c.norm(evt.JID).String()
		_ = c.messages.exec(c.ctx, "DELETE FROM unfeed_messages WHERE conversation = ?", id)
		err = c.emit("conversationDeleted", map[string]any{"conversationId": id})
	case *events.MediaRetry:
		c.lock.Lock()
		waiting := c.retries[evt.MessageID]
		c.lock.Unlock()
		if waiting != nil {
			select {
			case waiting <- evt:
			default:
			}
		}
	}
	if err != nil {
		c.log.Text("error", fmt.Sprintf("the app couldn't save %T: %v", raw, err))
	}
	return err == nil
}

// where names the lines that led to a panic, without any values.
func where() string {
	pcs := make([]uintptr, 12)
	frames, out := runtime.CallersFrames(pcs[:runtime.Callers(4, pcs)]), ""
	for {
		f, more := frames.Next()
		out += fmt.Sprintf(" %s:%d", path.Base(f.File), f.Line)
		if !more {
			return out
		}
	}
}

func (c *Client) emitPeople() error {
	all, err := c.cli.Store.Contacts.GetAllContacts(c.ctx)
	if err != nil {
		return nil
	}
	people := make([]igcore.User, 0, len(all))
	for jid, info := range all {
		if u := userOf(c.norm(jid), info); u.Name != "" {
			people = append(people, u)
		}
	}
	return c.emit("people", map[string]any{"people": people})
}

func (c *Client) conversation(s *types.MessageSource) types.JID {
	if s.IsGroup {
		return s.Chat.ToNonAD()
	}
	if s.IsFromMe {
		return c.norm(s.Chat, s.RecipientAlt)
	}
	return c.norm(s.Chat, s.SenderAlt)
}

func (c *Client) header(info *types.MessageInfo) *igcore.Message {
	sender := c.norm(info.Sender, info.SenderAlt).String()
	if info.IsFromMe {
		sender = c.ownID()
	}
	return &igcore.Message{ID: info.ID, OTID: info.ID, ConversationID: c.conversation(&info.MessageSource).String(), SenderID: sender, Timestamp: info.Timestamp.UnixMilli()}
}

// convert saves the message in the local table and returns what the app shows, or nil if there's nothing to show.
func (c *Client) convert(evt *events.Message, unread bool) (*igcore.Message, error) {
	m := c.header(&evt.Info)
	content := evt.Message
	if evt.IsViewOnce {
		m.Kind = "viewonce"
	} else if !fill(m, content) {
		return nil, nil
	}
	info := contextOf(content)
	if id := info.GetStanzaID(); id != "" {
		m.Reply = &igcore.Reply{ID: id, Text: describe(events.UnwrapMessage(info.GetQuotedMessage()))}
		if jid, err := types.ParseJID(info.GetParticipant()); err == nil {
			m.Reply.SenderID = c.norm(jid).String()
		}
	}
	timer := info.GetExpiration()
	if evt.SourceWebMsg != nil && evt.SourceWebMsg.GetEphemeralDuration() > 0 {
		timer = evt.SourceWebMsg.GetEphemeralDuration()
	}
	if timer > 0 && (evt.IsEphemeral || evt.SourceWebMsg.GetEphemeralDuration() > 0) {
		m.ExpiresAt = m.Timestamp + int64(timer)*1000
		if m.ExpiresAt < time.Now().UnixMilli() {
			return nil, nil
		}
	}
	if m.Kind == "viewonce" {
		return m, nil // nothing to keep: the file must not be opened here
	}
	s := &stored{ID: m.ID, Conversation: m.ConversationID, Chat: evt.Info.Chat.ToNonAD(), Sender: evt.Info.Sender.ToNonAD(), FromMe: evt.Info.IsFromMe,
		TS: m.Timestamp, Unread: unread && !evt.Info.IsFromMe, Expires: m.ExpiresAt, Raw: content}
	if err := c.messages.put(c.ctx, s); err != nil {
		return nil, err
	}
	m.Timestamp = s.TS
	return m, nil
}

func (c *Client) handleMessage(evt *events.Message) error {
	if !wanted(evt.Info.Chat) {
		return nil
	}
	conversation := c.conversation(&evt.Info.MessageSource).String()
	send := func(kind string, fields map[string]any) error {
		fields["conversationId"] = conversation
		return c.emit(kind, fields)
	}
	if secret := evt.Message.GetSecretEncryptedMessage(); secret != nil {
		if secret.GetTargetMessageKey() == nil {
			return nil
		}
		plain, err := c.cli.DecryptSecretEncryptedMessage(c.ctx, evt)
		if err != nil || plain.GetProtocolMessage() == nil {
			return nil
		}
		evt.Message = plain
	}
	if r := evt.Message.GetEncReactionMessage(); r != nil {
		if r.GetTargetMessageKey() == nil {
			return nil
		}
		plain, err := c.cli.DecryptReaction(c.ctx, evt)
		if err != nil {
			return nil
		}
		if plain.Key == nil {
			plain.Key = r.GetTargetMessageKey()
		}
		evt.Message.ReactionMessage = plain
	}
	if r := evt.Message.GetReactionMessage(); r != nil {
		return send("reaction", map[string]any{"messageId": r.GetKey().GetID(), "senderId": c.header(&evt.Info).SenderID, "emoji": r.GetText()})
	}
	if p := evt.Message.GetProtocolMessage(); p != nil {
		id := p.GetKey().GetID()
		original, _ := c.messages.get(c.ctx, id)
		sameSender := original != nil && (original.FromMe && evt.Info.IsFromMe || !original.FromMe && !evt.Info.IsFromMe && c.norm(original.Sender) == c.norm(evt.Info.Sender, evt.Info.SenderAlt))
		switch p.GetType().String() {
		case "REVOKE":
			// In groups an admin may delete for everyone. WhatsApp's server checks that.
			if original == nil || original.Conversation != conversation || !(sameSender || evt.Info.IsGroup) {
				return nil
			}
			if err := c.messages.exec(c.ctx, "DELETE FROM unfeed_messages WHERE id = ?", id); err != nil {
				return err
			}
			return send("delete", map[string]any{"messageId": id})
		case "MESSAGE_EDIT":
			if !sameSender || p.GetEditedMessage() == nil {
				return nil
			}
			var edited igcore.Message
			edited.ID = id
			fill(&edited, p.GetEditedMessage())
			original.Raw = p.GetEditedMessage()
			if mediaOf(original.Raw) == nil || mediaOf(original.Raw).GetDirectPath() != "" {
				_ = c.messages.put(c.ctx, original)
			}
			return send("edit", map[string]any{"messageId": id, "text": edited.Text})
		case "EPHEMERAL_SETTING":
			return c.messages.setTimer(c.ctx, conversation, p.GetEphemeralExpiration())
		}
		return nil
	}
	if evt.IsEphemeral {
		_ = c.messages.setTimer(c.ctx, conversation, contextOf(evt.Message).GetExpiration())
	}
	m, err := c.convert(evt, true)
	if m == nil || err != nil {
		return err
	}
	return send("message", map[string]any{"message": m})
}

func (c *Client) handleReceipt(evt *events.Receipt) error {
	if !wanted(evt.Chat) {
		return nil
	}
	switch evt.Type {
	case types.ReceiptTypeRead, types.ReceiptTypeReadSelf, types.ReceiptTypePlayed:
	default:
		return nil
	}
	chat, user := c.conversation(&evt.MessageSource).String(), c.norm(evt.Sender, evt.SenderAlt).String()
	at := evt.Timestamp.UnixMilli() + 999 // whole seconds, like the messages
	if evt.IsFromMe {
		user = c.ownID()
		if err := c.messages.markRead(c.ctx, chat, at); err != nil {
			return err
		}
	}
	return c.emit("read", map[string]any{"conversationId": chat, "userId": user, "timestamp": at})
}

// handleHistory saves what the main phone sends after linking. It decides how far back that goes.
func (c *Client) handleHistory(evt *events.HistorySync) error {
	for _, h := range evt.Data.GetConversations() {
		jid, err := types.ParseJID(h.GetID())
		if err != nil || !wanted(jid) || h.GetIsParentGroup() {
			continue
		}
		pn, _ := types.ParseJID(h.GetPnJID())
		id := c.norm(jid, pn)
		conv := &igcore.Conversation{
			ID: id.String(), ThreadID: id.String(), Key: id.String(), Group: id.Server == types.GroupServer, Title: h.GetName(),
			LastActivity: int64(max(h.GetConversationTimestamp(), h.GetLastMsgTimestamp())) * 1000, Unread: int(h.GetUnreadCount()),
			Pinned: h.GetPinned() > 0, Muted: h.GetMuteEndTime() > uint64(time.Now().Unix()) || int64(h.GetMuteEndTime()) < 0,
			Users: []igcore.User{}, Partial: true,
		}
		if conv.Unread == 0 && h.GetMarkedAsUnread() {
			conv.Unread = 1
		}
		if h.GetEphemeralExpiration() > 0 {
			_ = c.messages.setTimer(c.ctx, conv.ID, h.GetEphemeralExpiration())
		}
		if conv.Group {
			conv.Image = "wa-avatar:" + conv.ID
			if conv.Title != "" {
				_ = c.messages.setName(c.ctx, conv.ID, conv.Title)
			}
			for _, p := range h.GetParticipant() {
				if member, err := types.ParseJID(p.GetUserJID()); err == nil && c.norm(member).String() != c.ownID() {
					conv.Users = append(conv.Users, c.person(member))
				}
			}
		} else {
			conv.Users = []igcore.User{c.person(id)}
		}
		// Newest first in the list, so go backwards to keep the order within a second.
		list := h.GetMessages()
		for i := len(list) - 1; i >= 0; i-- {
			web := list[i].GetMessage()
			if web.GetMessage() == nil {
				continue
			}
			parsed, err := c.cli.ParseWebMessage(jid, web)
			if err != nil {
				continue
			}
			m, err := c.convert(parsed, i < conv.Unread)
			if err != nil {
				return err
			} else if m == nil {
				continue
			}
			for _, r := range web.GetReactions() {
				if r.GetText() == "" {
					continue
				}
				who := c.ownID()
				if !r.GetKey().GetFromMe() {
					who = m.ConversationID
					if by, err := types.ParseJID(r.GetKey().GetParticipant()); err == nil && !by.IsEmpty() {
						who = c.norm(by).String()
					}
				}
				m.Reactions = append(m.Reactions, igcore.Reaction{SenderID: who, Emoji: r.GetText()})
			}
			conv.Messages = append(conv.Messages, m)
		}
		if len(conv.Messages) == 0 && conv.LastActivity == 0 {
			continue
		}
		if err = c.emit("history", map[string]any{"conversation": conv}); err != nil {
			return err
		}
	}
	if len(evt.Data.GetPushnames()) > 0 {
		return c.emitPeople()
	}
	return nil
}

// Diagnostics is a short technical log without phone numbers, keys, links or message text.
func (c *Client) Diagnostics() string { return c.log.String() }

func place(name string, lat, long float64) string {
	return strings.TrimSpace(fmt.Sprintf("📍 %s\nhttps://www.openstreetmap.org/?mlat=%.5f&mlon=%.5f#map=16/%.5f/%.5f", name, lat, long, lat, long))
}
