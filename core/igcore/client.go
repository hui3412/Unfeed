// Package igcore runs mautrix-meta's Instagram client inside the phone app.
//
// There is no server in between: the app talks to Instagram directly, the same way
// instagram.com does in a browser. gomobile turns this package into an Android library,
// so exported functions may only use simple types. Everything structured is JSON.
package igcore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/rs/zerolog"
	"go.mau.fi/util/exhttp"
	"go.mau.fi/util/jsontime"

	"github.com/hui3412/unfeed/core/logbuf"

	"go.mau.fi/mautrix-meta/pkg/instameow"
	"go.mau.fi/mautrix-meta/pkg/instameow/slidetypes"
	"go.mau.fi/mautrix-meta/pkg/messagix/cookies"
	"go.mau.fi/mautrix-meta/pkg/messagix/dgw"
	"go.mau.fi/mautrix-meta/pkg/messagix/httpclient"
	"go.mau.fi/mautrix-meta/pkg/messagix/methods"
	"go.mau.fi/mautrix-meta/pkg/messagix/types"
	"go.mau.fi/mautrix-meta/pkg/messagix/useragent"
)

// Listener receives events as JSON: {"type": "...", ...}. Calls come one at a time.
// Returning an error for a message event makes Instagram send it again later.
type Listener interface {
	OnEvent(event string) error
}

// UserAgent is what the login page has to use, so that the session looks the same afterwards.
func UserAgent() string { return useragent.UserAgent }

// NewOTID makes an ID for an outgoing message. The same ID comes back with the server's copy.
func NewOTID() string { return id(methods.GenerateEpochID()) }

const requestTimeout = 60 * time.Second

var errLoggedOut = errors.New("logged_out")

// Session is everything needed to continue later. It holds secrets: the app must encrypt it.
type Session struct {
	Cookies *cookies.Cookies `json:"cookies"`
	State   json.RawMessage  `json:"state,omitempty"`
	SeqID   int64            `json:"seqId,omitempty"`
	SeqTS   int64            `json:"seqTs,omitempty"`
	OwnID   int64            `json:"ownId,omitempty"`
}

type Client struct {
	cli      *instameow.Client
	listener Listener
	log      *logbuf.Buffer
	ctx      context.Context
	cancel   context.CancelFunc

	emitLock sync.Mutex

	lock       sync.Mutex // guards what is below
	session    Session
	connecting bool
	stopped    bool
	lastFull   time.Time
	resnapshot bool
}

// NewClient continues a session. sessionJSON is either a saved session or {"cookies": {...}} after login.
func NewClient(sessionJSON string, listener Listener) (*Client, error) {
	s := Session{Cookies: &cookies.Cookies{Platform: types.Instagram}}
	if err := json.Unmarshal([]byte(sessionJSON), &s); err != nil {
		return nil, errors.New("the saved session can't be read") // the parser's error could quote a secret
	}
	if s.Cookies == nil {
		return nil, errLoggedOut
	}
	s.Cookies.Platform = types.Instagram
	if missing := s.Cookies.GetMissingCookieNames(); len(missing) > 0 {
		return nil, fmt.Errorf("login incomplete: missing %v", missing)
	}
	c := &Client{listener: listener, session: s, log: logbuf.New()}
	c.ctx, c.cancel = context.WithCancel(context.Background())
	logger := zerolog.New(c.log).Level(zerolog.DebugLevel).With().Timestamp().Logger()
	c.ctx = logger.WithContext(c.ctx)
	c.cli = instameow.NewClient(instameow.ClientParams{
		Cookies: s.Cookies, Log: logger, Settings: exhttp.SensibleClientSettings, EventHandler: c.handle, OwnFBID: s.OwnID,
	})
	return c, nil
}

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

func (c *Client) status(state string, err error) {
	fields := map[string]any{"state": state}
	if err != nil {
		code, openURL := describe(err)
		fields["error"], fields["detail"] = code, c.log.Scrub(err.Error())
		if openURL != "" {
			fields["url"] = openURL
		}
	}
	_ = c.emit("status", fields)
}

// describe maps an error to a code the app has words for. Account checks are never worked around:
// the app opens Instagram's own page and the person completes them there.
func describe(err error) (code, openURL string) {
	openURL = httpclient.GetErrorRedirectURL(err)
	if openURL != "" && !strings.HasPrefix(openURL, "https://www.instagram.com/") && !strings.HasPrefix(openURL, "https://www.facebook.com/") {
		openURL = "https://www.instagram.com/"
	}
	switch {
	case errors.Is(err, httpclient.ErrChallengeRequired), errors.Is(err, httpclient.ErrCheckpointRequired):
		return "challenge", firstOf(openURL, "https://www.instagram.com/")
	case errors.Is(err, httpclient.ErrConsentRequired):
		return "consent", firstOf(openURL, "https://www.instagram.com/")
	case errors.Is(err, httpclient.ErrAccountSuspended):
		return "suspended", firstOf(openURL, "https://www.instagram.com/")
	case errors.Is(err, types.ErrContentUnavailable):
		return "restricted", "https://www.instagram.com/"
	case errors.Is(err, errLoggedOut), errors.Is(err, httpclient.ErrTokenInvalidated), dgw.IsUnauthorized(err), errors.Is(err, instameow.ErrUserIDMissing):
		return "logged_out", ""
	case errors.Is(err, httpclient.ErrRateLimited):
		return "rate_limited", ""
	case errors.Is(err, instameow.ErrMediaNotFound), errors.Is(err, instameow.ErrThreadNotFound):
		return "not_found", ""
	}
	return "network", ""
}

// needsPerson is true when retrying can't help.
func needsPerson(code string) bool {
	switch code {
	case "challenge", "consent", "suspended", "restricted", "logged_out":
		return true
	}
	return false
}

// apiError keeps the code in front, so Kotlin can read it from the exception message.
func (c *Client) apiError(err error) error {
	if err == nil {
		return nil
	}
	code, _ := describe(err)
	return fmt.Errorf("%s: %s", code, c.log.Scrub(err.Error()))
}

func (c *Client) saveSession() {
	c.lock.Lock()
	s := c.session
	c.lock.Unlock()
	_ = c.emit("session", map[string]any{"session": s})
}

// Connect starts the connection and returns at once. Progress arrives as "status" events.
func (c *Client) Connect() {
	c.lock.Lock()
	if c.connecting || c.stopped {
		c.lock.Unlock()
		return
	}
	c.connecting = true
	c.lock.Unlock()
	go func() {
		defer c.guard("connect")
		c.connect(false)
	}()
}

func (c *Client) guard(where string) {
	if v := recover(); v != nil {
		zerolog.Ctx(c.ctx).Error().Str("where", where).Any("panic", v).Msg("Panic")
		c.lock.Lock()
		c.connecting = false
		c.lock.Unlock()
		c.status("error", fmt.Errorf("internal error in %s: %v", where, v))
	}
}

func (c *Client) connect(forceInbox bool) {
	c.status("connecting", nil)
	c.lock.Lock()
	s := c.session
	c.lock.Unlock()
	if !forceInbox && s.SeqID != 0 && len(s.State) > 0 {
		c.cli.SetSeqID(s.SeqID, time.UnixMilli(s.SeqTS))
		if err := c.cli.LoadState(s.State); err == nil {
			c.cli.Connect(c.ctx) // returns when the connection is over for good
			c.finished()
			return
		}
	}
	var err error
	for attempt := range 8 {
		if attempt > 0 {
			select {
			case <-time.After(time.Duration(1<<attempt) * time.Second):
			case <-c.ctx.Done():
				return
			}
		}
		if err = c.loadInbox(); err == nil {
			c.cli.Connect(c.ctx)
			c.finished()
			return
		}
		code, _ := describe(err)
		if needsPerson(code) || c.ctx.Err() != nil {
			break
		}
		c.status("reconnecting", err)
	}
	c.lock.Lock()
	c.connecting = false
	c.lock.Unlock()
	if c.ctx.Err() == nil {
		c.status("error", err)
	}
}

func (c *Client) finished() {
	c.lock.Lock()
	again := c.resnapshot && !c.stopped
	c.resnapshot = false
	c.connecting = again
	c.lock.Unlock()
	if again && c.ctx.Err() == nil {
		c.connect(true)
	}
}

func (c *Client) loadInbox() error {
	c.lock.Lock()
	c.lastFull = time.Now()
	c.lock.Unlock()
	ctx, cancel := context.WithTimeout(c.ctx, 2*requestTimeout)
	defer cancel()
	started := time.Now()
	viewer, mailbox, err := c.cli.LoadIndex(ctx)
	if err != nil {
		return err
	}
	own := c.cli.GetOwnFBID()
	if own == 0 {
		return errors.New("own account ID missing from the inbox page")
	}
	c.lock.Lock()
	c.session.OwnID = own
	c.lock.Unlock()
	err = c.emit("inbox", map[string]any{
		"viewer":        User{ID: id(own), IGID: viewer.ID, Username: viewer.GetUsername(), Name: viewer.GetName(), Avatar: viewer.Data.ProfilePicURL},
		"conversations": c.convertThreads(mailbox.ThreadsByFolder, mailbox.PinnedThreadsV2),
		"cursor":        mailbox.ThreadsByFolder.PageInfo.EndCursor,
		"hasMore":       mailbox.ThreadsByFolder.PageInfo.HasNextPage,
	})
	if err != nil {
		return err
	}
	c.lock.Lock()
	c.session.SeqID, c.session.SeqTS = mailbox.UQSeqID, millis(started)
	c.lock.Unlock()
	c.saveSession()
	return nil
}

func (c *Client) ownID() int64 {
	c.lock.Lock()
	defer c.lock.Unlock()
	return c.session.OwnID
}

func (c *Client) convertThreads(edges slidetypes.Edged[slidetypes.Node[slidetypes.WrappedThreadInfo]], pinned []slidetypes.WrappedThreadInfo) []*Conversation {
	out, seen := []*Conversation{}, map[string]bool{}
	add := func(t *slidetypes.ThreadInfo) {
		if t != nil && !seen[t.ID] {
			seen[t.ID] = true
			out = append(out, convertConversation(t, c.ownID()))
		}
	}
	for _, p := range pinned {
		add(p.AsIGDirectThread)
	}
	for _, e := range edges.Edges {
		add(e.Node.AsIGDirectThread)
	}
	return out
}

// Disconnect stops everything. The client can't be used again.
func (c *Client) Disconnect() {
	c.lock.Lock()
	c.stopped = true
	c.lock.Unlock()
	c.cancel()
	c.cli.Disconnect()
}

// Poke retries the connection at once, for example when the phone is back online.
func (c *Client) Poke() {
	c.lock.Lock()
	running := c.connecting
	c.lock.Unlock()
	if running {
		c.cli.ForceReconnect()
	} else {
		c.Connect()
	}
}

func (c *Client) stopWith(state string, err error) error {
	c.status(state, err)
	return fmt.Errorf("stop: %w", err)
}

func (c *Client) handle(ctx context.Context, raw slidetypes.ClientEvent) error {
	switch evt := raw.(type) {
	case *slidetypes.Connected:
		c.status("connected", nil)
	case *slidetypes.Disconnected:
		c.lock.Lock()
		recent := time.Since(c.lastFull) < time.Hour
		if !recent && (dgw.IsUnauthorized(evt.Error) || errors.Is(evt.Error, instameow.ErrMainStreamRejected)) {
			c.resnapshot = true // the cached state may just be old: try once from scratch
			c.lock.Unlock()
			return errors.New("reloading the inbox")
		}
		c.lock.Unlock()
		if dgw.IsUnauthorized(evt.Error) || errors.Is(evt.Error, instameow.ErrUserIDMissing) || errors.Is(evt.Error, instameow.ErrMainStreamRejected) {
			return c.stopWith("error", fmt.Errorf("%w: %w", errLoggedOut, evt.Error))
		} else if evt.FailureCount > 5 && errors.Is(evt.Error, instameow.ErrMainStreamClosed) {
			return c.stopWith("error", evt.Error)
		}
		c.status("reconnecting", evt.Error)
	case *slidetypes.AuthError:
		c.status("error", evt.Error)
	case *slidetypes.ResnapshotRequired:
		c.lock.Lock()
		c.resnapshot = true
		c.lock.Unlock()
	case *slidetypes.SeqIDUpdate:
		c.lock.Lock()
		c.session.SeqID, c.session.SeqTS = evt.SeqID, millis(evt.Timestamp)
		c.lock.Unlock()
		c.saveSession()
	case *slidetypes.ReconnectionStateUpdate:
		c.lock.Lock()
		c.session.State = evt.State
		c.lock.Unlock()
		c.saveSession()
	case *slidetypes.TypingNotification:
		return c.emit("typing", map[string]any{"threadId": evt.ThreadID, "igid": id(evt.SenderID), "active": evt.ActivityStatus != 0})
	case *slidetypes.Delta:
		return c.handleDelta(ctx, evt)
	}
	return nil
}

func (c *Client) handleDelta(ctx context.Context, d *slidetypes.Delta) (err error) {
	defer func() {
		if v := recover(); v != nil {
			err = fmt.Errorf("panic: %v", v)
		}
	}()
	if d.ParseErr != nil {
		return nil
	}
	thread := d.ThreadIGID
	send := func(kind string, fields map[string]any) error {
		fields["conversationId"] = thread
		return c.emit(kind, fields)
	}
	message := func(m *slidetypes.Message) error {
		if m == nil {
			return nil
		}
		if thread == "" {
			thread = m.ThreadFBID
		}
		return send("message", map[string]any{"message": convertMessage(m, thread)})
	}
	switch evt := d.Data.(type) {
	case *slidetypes.NewMessageEvent:
		return message(evt.Message)
	case *slidetypes.AdminMessageEvent:
		return message(evt.Message)
	case *slidetypes.EditMessageEvent:
		return send("edit", map[string]any{"messageId": evt.MessageID, "text": evt.TextBody})
	case *slidetypes.DeleteMessageEvent:
		return send("delete", map[string]any{"messageId": evt.MessageID})
	case *slidetypes.CreateReactionEvent:
		return send("reaction", map[string]any{"messageId": evt.MessageID, "senderId": id(evt.Reaction.SenderFBID), "emoji": evt.Reaction.Reaction})
	case *slidetypes.DeleteReactionEvent:
		return send("reaction", map[string]any{"messageId": evt.MessageID, "senderId": id(evt.Reaction.SenderFBID), "emoji": ""})
	case *slidetypes.MarkReadEvent:
		return send("read", map[string]any{"userId": id(c.ownID()), "timestamp": millis(evt.ReadTimestampMS.Time)})
	case *slidetypes.ReadReceiptEvent:
		return send("read", map[string]any{"userId": id(evt.ReadReceipt.ParticipantFBID), "timestamp": millis(evt.ReadReceipt.WatermarkTimestampMS.Time)})
	case *slidetypes.MarkUnreadEvent:
		return send("unread", map[string]any{"unread": evt.MarkedAsUnread})
	case *slidetypes.DeleteThreadEvent:
		return send("conversationDeleted", map[string]any{})
	case *slidetypes.MuteThreadEvent:
		return send("conversation", map[string]any{"muted": evt.IsMutedNow})
	case *slidetypes.PinThreadEvent:
		return send("conversation", map[string]any{"pinned": evt.IsPinned})
	case *slidetypes.UpdateThreadNameEvent:
		if err := send("conversation", map[string]any{"title": evt.ThreadName}); err != nil {
			return err
		}
		return message(evt.Message)
	case *slidetypes.UpdateThreadImageEvent:
		if err := send("conversation", map[string]any{"image": evt.ThreadImage.URI}); err != nil {
			return err
		}
		return message(evt.Message)
	case *slidetypes.ParticipantJoinEvent:
		if err := message(evt.Message); err != nil {
			return err
		}
		return send("refresh", map[string]any{})
	case *slidetypes.ParticipantLeaveEvent:
		if evt.LeftParticipantFBID == c.ownID() {
			return send("conversationDeleted", map[string]any{})
		}
		if err := message(evt.Message); err != nil {
			return err
		}
		return send("refresh", map[string]any{})
	case *slidetypes.UpdateThreadFolderEvent, *slidetypes.AdminChangeEvent:
		return send("refresh", map[string]any{})
	}
	return nil
}

func (c *Client) request() (context.Context, context.CancelFunc) {
	return context.WithTimeout(c.ctx, requestTimeout)
}

func (c *Client) json(v any, err error) (string, error) {
	if err != nil {
		return "", c.apiError(err)
	}
	data, err := json.Marshal(v)
	return string(data), err
}

// LoadConversations returns the next page: {"conversations": [], "cursor": "", "hasMore": true}.
func (c *Client) LoadConversations(cursor string, requests bool) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	folder := "INBOX"
	if requests {
		folder = "PENDING"
	}
	resp, err := c.cli.PaginateMailbox(ctx, slidetypes.MakePaginateMailboxRequest(c.ownID(), cursor, folder, nil))
	if err == nil && resp.Mailbox == nil {
		err = errors.New("empty inbox response")
	}
	if err != nil {
		return c.json(nil, err)
	}
	p := resp.Mailbox.ThreadsByFolder
	return c.json(map[string]any{"conversations": c.convertThreads(p, nil), "cursor": p.PageInfo.EndCursor, "hasMore": p.PageInfo.HasNextPage}, nil)
}

// GetConversation returns a conversation with its newest messages.
func (c *Client) GetConversation(conversationID string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	conv, err := c.getConversation(ctx, conversationID)
	return c.json(conv, err)
}

func (c *Client) getConversation(ctx context.Context, conversationID string) (*Conversation, error) {
	resp, err := c.cli.GetThread(ctx, slidetypes.MakeGetThreadInfoRequest(conversationID))
	if err != nil {
		return nil, err
	} else if resp.ThreadInfo.AsIGDirectThread == nil {
		return nil, instameow.ErrThreadNotFound
	}
	return convertConversation(resp.ThreadInfo.AsIGDirectThread, c.ownID()), nil
}

// LoadMessages returns older messages: {"messages": [], "cursor": "", "hasOlder": true}.
func (c *Client) LoadMessages(conversationID, cursor string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	resp, err := c.cli.PaginateMessages(ctx, &slidetypes.PaginateMessagesRequest{
		AfterCursor: &cursor, ThreadID: conversationID, FirstN: 20, InitialMessagePageCount: 20,
	})
	if err == nil && (resp.ThreadInfo.AsIGDirectThread == nil || resp.ThreadInfo.AsIGDirectThread.Messages == nil) {
		err = instameow.ErrThreadNotFound
	}
	if err != nil {
		return c.json(nil, err)
	}
	page, messages := resp.ThreadInfo.AsIGDirectThread.Messages, []*Message{}
	for _, e := range page.Edges {
		if e.Node != nil {
			messages = append(messages, convertMessage(e.Node, conversationID))
		}
	}
	return c.json(map[string]any{"messages": messages, "cursor": page.PageInfo.EndCursor, "hasOlder": page.PageInfo.HasNextPage}, nil)
}

func optional(s string) *string {
	if s == "" {
		return nil
	}
	return &s
}

func (c *Client) sent(m slidetypes.SentMessage, err error) (string, error) {
	return c.json(map[string]any{"id": m.ID, "timestamp": millis(m.TimestampMS.Time)}, err)
}

// SendText sends to a conversation or, when conversationID is empty, starts one with a person.
func (c *Client) SendText(conversationID, recipientIGID, text, replyToID, otid string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	req := &slidetypes.SendTextRequest{
		IGThreadIGID: optional(conversationID), OfflineThreadingID: otid, ReplyToMessageID: optional(replyToID),
		Text: slidetypes.SensitiveString{Value: text}, SendAttribution: optional("igd_web_chat_tab:in_thread"),
	}
	if conversationID == "" {
		req.RecipientIGIDs = []string{recipientIGID}
	}
	resp, err := c.cli.SendMessage(ctx, req)
	if err != nil {
		return c.json(nil, err)
	}
	return c.sent(resp.GetMessage(), nil)
}

const maxUpload = 100 << 20

// SendFile uploads a file and sends it. waveformJSON is a list of loudness values from 0 to 1 for voice messages.
func (c *Client) SendFile(conversationID, filePath, mimeType string, voice bool, durationMS int, waveformJSON, replyToID, otid string) (string, error) {
	ctx, cancel := context.WithTimeout(c.ctx, 5*time.Minute)
	defer cancel()
	info, err := os.Stat(filePath)
	if err != nil {
		return "", errors.New("file: can't be opened")
	} else if info.Size() > maxUpload {
		return "", errors.New("file: too large")
	}
	data, err := os.ReadFile(filePath)
	if err != nil {
		return "", errors.New("file: can't be read")
	}
	media := &httpclient.MercuryUploadMedia{Filename: path.Base(filePath), MimeType: mimeType, MediaData: data, IsVoiceClip: voice}
	if voice {
		var amplitudes []float64
		if json.Unmarshal([]byte(waveformJSON), &amplitudes) == nil && len(amplitudes) > 0 {
			rate := 9
			if durationMS > 0 {
				rate = max(len(amplitudes)*1000/durationMS, 1)
			}
			media.WaveformData = &httpclient.WaveformData{Amplitudes: amplitudes, SamplingFrequency: rate}
		}
	}
	mediaID, err := c.cli.GetHTTP().SendInstagramRUploadRequest(ctx, media)
	if err != nil {
		threadKey, _ := strconv.ParseInt(conversationID, 10, 64)
		var resp *types.MercuryUploadResponse
		if resp, err = c.cli.GetHTTP().SendMercuryUploadRequest(ctx, threadKey, media); err == nil && resp.Payload.RealMetadata != nil {
			mediaID = resp.Payload.RealMetadata.GetFbId()
		}
	}
	if err == nil && mediaID == 0 {
		err = errors.New("the upload returned no file ID")
	}
	if err != nil {
		return c.json(nil, err)
	}
	resp, err := c.cli.SendMedia(ctx, &slidetypes.SendMediaRequest{
		AttachmentFBID: id(mediaID), ThreadID: conversationID, OfflineThreadingID: otid, ReplyToMessageID: optional(replyToID),
	})
	if err != nil {
		return c.json(nil, err)
	}
	return c.sent(resp.GetMessage(), nil)
}

// React sets the reaction, or removes it when remove is true.
func (c *Client) React(conversationID, messageID, emoji string, remove bool) error {
	ctx, cancel := c.request()
	defer cancel()
	status := slidetypes.ReactionStatusCreated
	if remove {
		status = slidetypes.ReactionStatusDeleted
	}
	_, err := c.cli.SendReaction(ctx, &slidetypes.CreateReactionRequest{Input: slidetypes.ReactionInput{
		Emoji: emoji, MessageID: messageID, ReactionStatus: status, ThreadID: conversationID,
	}})
	return c.apiError(err)
}

func (c *Client) EditMessage(conversationID, messageID, text string) error {
	ctx, cancel := c.request()
	defer cancel()
	_, err := c.cli.EditMessage(ctx, &slidetypes.EditMessageRequest{
		ThreadID: conversationID, Body: slidetypes.SensitiveString{Value: text}, OfflineThreadingID: NewOTID(), TargetMessageID: messageID,
	})
	return c.apiError(err)
}

func (c *Client) Unsend(threadID, messageID string) error {
	ctx, cancel := c.request()
	defer cancel()
	_, err := c.cli.UnsendMessage(ctx, &slidetypes.UnsendMessageRequest{MessageID: messageID, SendData: slidetypes.SendData{ThreadID: threadID}})
	return c.apiError(err)
}

// MarkRead sends a read receipt up to a message.
func (c *Client) MarkRead(threadID, messageID string, timestamp int64) error {
	ctx, cancel := c.request()
	defer cancel()
	empty, meta := "", slidetypes.MarkReadMetadata{IGThreadIGID: threadID}
	_, err := c.cli.MarkRead(ctx, &slidetypes.MarkReadRequest{Metadata: meta, Data: slidetypes.MarkReadData{MessageID: messageID, ItemID: &empty}})
	if err == nil {
		_, err = c.cli.MarkReadValidation(ctx, &slidetypes.MarkReadRequest{Metadata: meta, Data: slidetypes.MarkReadData{
			MessageID: messageID, MessageTimestampMS: jsontime.UnixMilliString{Time: time.UnixMilli(timestamp)},
		}})
	}
	return c.apiError(err)
}

func (c *Client) SetTyping(threadID string, typing bool) error {
	ctx, cancel := context.WithTimeout(c.ctx, 10*time.Second)
	defer cancel()
	return c.apiError(c.cli.SetTyping(ctx, threadID, typing))
}

func (c *Client) AcceptRequest(conversationID string) error {
	ctx, cancel := c.request()
	defer cancel()
	_, err := c.cli.AcceptMessageRequest(ctx, &slidetypes.AcceptMessageRequestRequest{ThreadID: conversationID, OfflineThreadingID: NewOTID()})
	return c.apiError(err)
}

func (c *Client) DeleteConversation(conversationID string) error {
	ctx, cancel := c.request()
	defer cancel()
	_, err := c.cli.DeleteThread(ctx, &slidetypes.DeleteThreadRequest{ThreadID: conversationID})
	return c.apiError(err)
}

func (c *Client) Mute(conversationID string, muted bool) error {
	ctx, cancel := c.request()
	defer cancel()
	seconds := 0
	if muted {
		seconds = -1
	}
	_, err := c.cli.MuteThread(ctx, &slidetypes.MuteThreadRequest{ThreadID: conversationID, MuteSeconds: seconds, OfflineThreadingID: NewOTID()})
	return c.apiError(err)
}

// SearchUsers returns a list of users.
func (c *Client) SearchUsers(query string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	resp, err := c.cli.SearchUsers(ctx, query)
	if err != nil {
		return c.json(nil, err)
	}
	users := []User{}
	for _, r := range resp.Data.Results {
		if r != nil {
			users = append(users, User{ID: id(r.InteropMessagingUserFBID), IGID: r.PK, Username: r.Username, Name: r.FullName, Avatar: r.ProfilePicURL, Verified: r.IsVerified})
		}
	}
	return c.json(users, nil)
}

// FindConversation returns the direct conversation with a person, or a "not_found" error if there is none yet.
func (c *Client) FindConversation(userID string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	key, err := strconv.ParseInt(userID, 10, 64)
	if err != nil {
		return "", errors.New("not_found: bad user ID")
	}
	ids, err := c.cli.FetchThreadID(ctx, key)
	if err != nil {
		return c.json(nil, err)
	}
	conv, err := c.getConversation(ctx, ids.ShortID)
	return c.json(conv, err)
}

// FetchPost loads one shared Reel or post, and nothing around it. It needs the media ID or the link.
func (c *Client) FetchPost(mediaID, link string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	code := linkCode(link)
	if mediaID == "" || mediaID == "0" {
		var ok bool
		if mediaID, ok = mediaIDFromShortcode(code); !ok {
			return "", errors.New("not_found: not a Reel or post link")
		}
	}
	resp, err := c.cli.FetchMedia(ctx, mediaID, code)
	if err == nil && (resp == nil || len(resp.Items) == 0) {
		err = instameow.ErrMediaNotFound
	}
	if err != nil {
		return c.json(nil, err)
	}
	return c.json(convertPost(resp.Items[0]), nil)
}

// FetchStory loads the current Story of one person. It doesn't tell them it was seen.
func (c *Client) FetchStory(igid string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	resp, err := c.cli.FetchReel(ctx, []string{igid}, "")
	if err != nil {
		return c.json(nil, err)
	}
	post := &Post{AuthorID: igid, Items: []*MediaItem{}}
	reel, ok := resp.Reels[igid]
	if !ok && len(resp.ReelsMedia) == 1 {
		reel = resp.ReelsMedia[0]
	}
	if reel.User != nil {
		post.Author, post.AuthorName, post.AuthorAvatar = reel.User.Username, reel.User.FullName, reel.User.ProfilePicURL
	}
	for _, it := range reel.Items {
		if it != nil {
			item := convertItem(&it.Items)
			item.ExpiringAt = int64(it.ExpiringAt)
			post.Items = append(post.Items, item)
		}
	}
	if len(post.Items) == 0 {
		return c.json(nil, instameow.ErrMediaNotFound)
	}
	return c.json(post, nil)
}

// Logout ends the session on Instagram's side too.
func (c *Client) Logout() error {
	ctx, cancel := c.request()
	defer cancel()
	err := c.apiError(c.cli.Logout(ctx))
	c.Disconnect()
	return err
}

// Diagnostics is a short technical log without cookies, tokens, links or message text.
func (c *Client) Diagnostics() string { return c.log.String() }
