package wacore

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"io"
	"net/http"
	"os"
	"path"
	"sort"
	"strings"
	"time"

	"google.golang.org/protobuf/proto"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/appstate"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/proto/waMmsRetry"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"

	"github.com/hui3412/unfeed/core/igcore"
)

func parse(id string) (types.JID, error) {
	jid, err := types.ParseJID(id)
	if err != nil || jid.User == "" || !wanted(jid) {
		return jid, errors.New("not_found: not a WhatsApp conversation")
	}
	return jid, nil
}

// GetConversation returns who is in a conversation. Messages only ever arrive as events.
func (c *Client) GetConversation(conversationID string) (string, error) {
	jid, err := parse(conversationID)
	if err != nil {
		return "", err
	}
	if !c.Linked() {
		return c.json(nil, whatsmeow.ErrNotLoggedIn)
	}
	jid = c.norm(jid)
	conv := &igcore.Conversation{ID: jid.String(), ThreadID: jid.String(), Key: jid.String(), Users: []igcore.User{}, Partial: true}
	if jid.Server != types.GroupServer {
		conv.Users = append(conv.Users, c.person(jid))
		return c.json(conv, nil)
	}
	conv.Group, conv.Image = true, "wa-avatar:"+jid.String()
	conv.Title, _ = c.messages.chat(c.ctx, conv.ID)
	ctx, cancel := context.WithTimeout(c.ctx, 15*time.Second)
	defer cancel()
	info, err := c.cli.GetGroupInfo(ctx, jid)
	if err != nil {
		return c.json(conv, nil) // what is known is better than nothing
	}
	conv.Title, conv.LastActivity = info.Name, info.GroupCreated.UnixMilli()
	_ = c.messages.setName(c.ctx, conv.ID, info.Name)
	_ = c.messages.setTimer(c.ctx, conv.ID, info.DisappearingTimer)
	for _, p := range info.Participants {
		if id := c.norm(p.JID, p.PhoneNumber); id.String() != c.ownID() {
			conv.Users = append(conv.Users, c.person(id))
		}
	}
	return c.json(conv, nil)
}

func (c *Client) NewMessageID() string { return c.cli.GenerateMessageID() }

// contextFor adds what a message needs besides its content: the reply, and the timer of a disappearing chat.
func (c *Client) contextFor(ctx context.Context, conversationID, replyToID string) *waE2E.ContextInfo {
	var info *waE2E.ContextInfo
	if _, timer := c.messages.chat(ctx, conversationID); timer > 0 {
		info = &waE2E.ContextInfo{Expiration: &timer}
	}
	if original, _ := c.messages.get(ctx, replyToID); original != nil {
		if info == nil {
			info = &waE2E.ContextInfo{}
		}
		quoted := proto.Clone(original.Raw).(*waE2E.Message)
		quoted.MessageContextInfo = nil
		if own := contextOf(quoted); own != nil {
			own.QuotedMessage = nil // a quote inside a quote only makes messages bigger
		}
		info.StanzaID, info.Participant, info.QuotedMessage = &original.ID, proto.String(original.Sender.String()), quoted
	}
	return info
}

func (c *Client) send(ctx context.Context, conversationID, messageID string, m *waE2E.Message) (string, error) {
	jid, err := parse(conversationID)
	if err != nil {
		return "", err
	}
	resp, err := c.cli.SendMessage(ctx, jid, m, whatsmeow.SendRequestExtra{ID: messageID})
	if err != nil {
		return c.json(nil, err)
	}
	s := &stored{ID: resp.ID, Conversation: conversationID, Chat: jid, Sender: *c.cli.Store.ID, FromMe: true, TS: resp.Timestamp.UnixMilli(), Raw: m}
	s.Sender = s.Sender.ToNonAD()
	if !resp.Chat.IsEmpty() {
		s.Chat = resp.Chat.ToNonAD()
	}
	if !resp.Sender.IsEmpty() {
		s.Sender = resp.Sender.ToNonAD()
	}
	if timer := contextOf(m).GetExpiration(); timer > 0 {
		s.Expires = s.TS + int64(timer)*1000
	}
	_ = c.messages.put(c.ctx, s) // it was sent, so a full disk must not look like a failure
	return c.json(map[string]any{"id": resp.ID, "timestamp": s.TS, "expiresAt": s.Expires}, nil)
}

func (c *Client) SendText(conversationID, text, replyToID, messageID string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	return c.send(ctx, conversationID, messageID, &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
		Text: &text, ContextInfo: c.contextFor(ctx, conversationID, replyToID),
	}})
}

const maxUpload = 100 << 20

// SendFile uploads a file and sends it. Photos have to be JPEG and voice messages Opus in Ogg, or other phones can't open them.
func (c *Client) SendFile(conversationID, filePath, mimeType, name string, voice bool, durationMS int, waveformJSON, replyToID, messageID string) (string, error) {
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
	kind := whatsmeow.MediaDocument
	switch {
	case mimeType == "image/jpeg":
		kind = whatsmeow.MediaImage
	case mimeType == "video/mp4":
		kind = whatsmeow.MediaVideo
	case strings.HasPrefix(mimeType, "audio/"):
		kind = whatsmeow.MediaAudio
	}
	up, err := c.cli.Upload(ctx, data, kind)
	if err != nil {
		return c.json(nil, err)
	}
	m, extra := &waE2E.Message{}, c.contextFor(ctx, conversationID, replyToID)
	seconds := uint32((durationMS + 500) / 1000)
	switch kind {
	case whatsmeow.MediaImage:
		w, h, thumb := thumbnail(data)
		m.ImageMessage = &waE2E.ImageMessage{URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey, FileEncSHA256: up.FileEncSHA256, FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Mimetype: &mimeType, Width: &w, Height: &h, JPEGThumbnail: thumb, ContextInfo: extra}
	case whatsmeow.MediaVideo:
		m.VideoMessage = &waE2E.VideoMessage{URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey, FileEncSHA256: up.FileEncSHA256, FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Mimetype: &mimeType, Seconds: &seconds, StreamingSidecar: up.StreamingSidecar, ContextInfo: extra}
	case whatsmeow.MediaAudio:
		if voice {
			mimeType = "audio/ogg; codecs=opus"
		}
		m.AudioMessage = &waE2E.AudioMessage{URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey, FileEncSHA256: up.FileEncSHA256, FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Mimetype: &mimeType, Seconds: &seconds, PTT: &voice, Waveform: waveform(waveformJSON), StreamingSidecar: up.StreamingSidecar, ContextInfo: extra}
	default:
		name = firstOf(name, path.Base(filePath))
		m.DocumentMessage = &waE2E.DocumentMessage{URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey, FileEncSHA256: up.FileEncSHA256, FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Mimetype: &mimeType, FileName: &name, Title: &name, ContextInfo: extra}
	}
	return c.send(ctx, conversationID, messageID, m)
}

// waveform turns loudness values from 0 to 1 into the 64 bytes from 0 to 100 that WhatsApp draws.
func waveform(valuesJSON string) []byte {
	var values []float64
	if json.Unmarshal([]byte(valuesJSON), &values) != nil || len(values) == 0 {
		return nil
	}
	out := make([]byte, 64)
	for i := range out {
		out[i] = byte(max(0, min(100, values[i*len(values)/len(out)]*100)))
	}
	return out
}

// thumbnail returns the size of a JPEG and a small copy, which others see until they have downloaded the photo.
func thumbnail(data []byte) (width, height uint32, small []byte) {
	img, err := jpeg.Decode(bytes.NewReader(data))
	if err != nil {
		return
	}
	b := img.Bounds()
	width, height = uint32(b.Dx()), uint32(b.Dy())
	scale := max(float64(b.Dx()), float64(b.Dy())) / 72
	if scale <= 1 {
		return
	}
	dst := image.NewRGBA(image.Rect(0, 0, max(1, int(float64(b.Dx())/scale)), max(1, int(float64(b.Dy())/scale))))
	for y := range dst.Rect.Dy() {
		for x := range dst.Rect.Dx() {
			dst.Set(x, y, img.At(b.Min.X+int((float64(x)+0.5)*scale), b.Min.Y+int((float64(y)+0.5)*scale)))
		}
	}
	var buf bytes.Buffer
	if jpeg.Encode(&buf, dst, &jpeg.Options{Quality: 60}) == nil {
		small = buf.Bytes()
	}
	return
}

func (c *Client) known(ctx context.Context, messageID string) (*stored, error) {
	s, err := c.messages.get(ctx, messageID)
	if err != nil || s == nil {
		return nil, errors.New("not_found: this message isn't on the phone anymore")
	}
	return s, nil
}

// React sets the reaction, or removes it when emoji is empty.
func (c *Client) React(messageID, emoji string) error {
	ctx, cancel := c.request()
	defer cancel()
	s, err := c.known(ctx, messageID)
	if err != nil {
		return err
	}
	_, err = c.cli.SendMessage(ctx, s.Chat, c.cli.BuildReaction(s.Chat, s.Sender, s.ID, emoji))
	return c.apiError(err)
}

func (c *Client) EditMessage(messageID, text string) error {
	ctx, cancel := c.request()
	defer cancel()
	s, err := c.known(ctx, messageID)
	if err != nil {
		return err
	}
	m := &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{Text: &text, ContextInfo: contextOf(s.Raw)}}
	if _, err = c.cli.SendMessage(ctx, s.Chat, c.cli.BuildEdit(s.Chat, s.ID, m)); err != nil {
		return c.apiError(err)
	}
	s.Raw = m
	_ = c.messages.put(ctx, s)
	return nil
}

func (c *Client) Unsend(messageID string) error {
	ctx, cancel := c.request()
	defer cancel()
	s, err := c.known(ctx, messageID)
	if err != nil {
		return err
	}
	if _, err = c.cli.SendMessage(ctx, s.Chat, c.cli.BuildRevoke(s.Chat, types.EmptyJID, s.ID)); err != nil {
		return c.apiError(err)
	}
	return c.messages.exec(ctx, "DELETE FROM unfeed_messages WHERE id = ?", messageID)
}

// MarkRead sends read receipts for all unread messages up to a time.
func (c *Client) MarkRead(conversationID string, timestamp int64) error {
	ctx, cancel := c.request()
	defer cancel()
	list, err := c.messages.list(ctx, "conversation = ? AND unread = 1 AND from_me = 0 AND ts <= ? ORDER BY ts DESC LIMIT 1000", conversationID, timestamp)
	if err != nil {
		return c.apiError(err)
	}
	type from struct{ chat, sender types.JID }
	groups := map[from][]types.MessageID{}
	for _, s := range list {
		k := from{s.Chat, s.Sender}
		groups[k] = append(groups[k], s.ID)
	}
	for k, ids := range groups {
		for len(ids) > 0 {
			n := min(len(ids), 200)
			if err = c.cli.MarkRead(ctx, ids[:n], time.Now(), k.chat, k.sender); err != nil {
				return c.apiError(err)
			}
			ids = ids[n:]
		}
	}
	return c.messages.markRead(ctx, conversationID, timestamp)
}

func (c *Client) SetTyping(conversationID string, typing bool) error {
	jid, err := parse(conversationID)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(c.ctx, 10*time.Second)
	defer cancel()
	state := types.ChatPresencePaused
	if typing {
		state = types.ChatPresenceComposing
	}
	return c.apiError(c.cli.SendChatPresence(ctx, jid, state, types.ChatPresenceMediaText))
}

func (c *Client) Mute(conversationID string, muted bool) error {
	jid, err := parse(conversationID)
	if err != nil {
		return err
	}
	ctx, cancel := c.request()
	defer cancel()
	return c.apiError(c.cli.SendAppState(ctx, appstate.BuildMute(jid, muted, 0)))
}

// DeleteConversation removes it from all of the person's devices.
func (c *Client) DeleteConversation(conversationID string) error {
	jid, err := parse(conversationID)
	if err != nil {
		return err
	}
	ctx, cancel := c.request()
	defer cancel()
	last, err := c.messages.list(ctx, "conversation = ? ORDER BY ts DESC LIMIT 1", conversationID)
	if err != nil {
		return c.apiError(err)
	}
	if len(last) > 0 {
		if err = c.cli.SendAppState(ctx, appstate.BuildDeleteChat(jid, time.UnixMilli(last[0].TS), last[0].key(), false)); err != nil {
			return c.apiError(err)
		}
	}
	return c.messages.exec(ctx, "DELETE FROM unfeed_messages WHERE conversation = ?", conversationID)
}

// SearchPeople looks through the contacts. A phone number is also looked up at WhatsApp.
func (c *Client) SearchPeople(query string) (string, error) {
	ctx, cancel := c.request()
	defer cancel()
	q := strings.ToLower(strings.TrimSpace(query))
	digits := strings.Map(func(r rune) rune {
		if r >= '0' && r <= '9' {
			return r
		}
		return -1
	}, q)
	isNumber := len(digits) >= 7 && strings.Trim(q, "+0123456789 -()./") == ""
	all, err := c.cli.Store.Contacts.GetAllContacts(ctx)
	if err != nil {
		return c.json(nil, err)
	}
	users, seen := []igcore.User{}, map[string]bool{c.ownID(): true}
	add := func(u igcore.User) {
		if !seen[u.ID] {
			seen[u.ID] = true
			users = append(users, u)
		}
	}
	for jid, info := range all {
		if jid.Server != types.DefaultUserServer && jid.Server != types.HiddenUserServer {
			continue
		}
		names := strings.ToLower(info.FullName + "\n" + info.FirstName + "\n" + info.BusinessName + "\n" + info.PushName)
		if isNumber && strings.Contains(jid.User, digits) || !isNumber && strings.Contains(names, q) {
			add(userOf(c.norm(jid), info))
		}
	}
	sort.Slice(users, func(i, j int) bool { return strings.ToLower(users[i].Name) < strings.ToLower(users[j].Name) })
	if len(users) > 50 {
		users = users[:50]
	}
	if isNumber && len(users) == 0 {
		found, err := c.cli.IsOnWhatsApp(ctx, []string{"+" + digits})
		if err != nil {
			return c.json(nil, err)
		}
		for _, f := range found {
			if f.IsIn {
				add(c.person(c.norm(f.JID, f.PhoneNumber)))
			}
		}
	}
	return c.json(users, nil)
}

// Download saves the file of a message. Old files are gone from WhatsApp's server; then the main phone is asked to upload it again.
func (c *Client) Download(messageID, target string) error {
	ctx, cancel := context.WithTimeout(c.ctx, 5*time.Minute)
	defer cancel()
	s, err := c.known(ctx, messageID)
	if err != nil {
		return err
	}
	file := mediaOf(s.Raw)
	if file == nil {
		return errors.New("not_found: this message has no file")
	}
	err = c.downloadTo(ctx, file, target)
	if errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith403) || errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith404) || errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith410) || errors.Is(err, whatsmeow.ErrNoURLPresent) {
		var newPath string
		if newPath, err = c.askPhone(ctx, s, file.GetMediaKey()); err == nil {
			setDirectPath(s.Raw, newPath)
			_ = c.messages.put(ctx, s)
			err = c.downloadTo(ctx, file, target)
		}
	}
	return c.apiError(err)
}

func (c *Client) downloadTo(ctx context.Context, file media, target string) error {
	f, err := os.Create(target)
	if err != nil {
		return err
	}
	err = c.cli.DownloadToFile(ctx, file, f)
	if closeErr := f.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		_ = os.Remove(target)
	}
	return err
}

func (c *Client) askPhone(ctx context.Context, s *stored, key []byte) (string, error) {
	answer := make(chan *events.MediaRetry, 1)
	c.lock.Lock()
	c.retries[s.ID] = answer
	c.lock.Unlock()
	defer func() {
		c.lock.Lock()
		delete(c.retries, s.ID)
		c.lock.Unlock()
	}()
	info := &types.MessageInfo{ID: s.ID, MessageSource: types.MessageSource{Chat: s.Chat, Sender: s.Sender, IsFromMe: s.FromMe, IsGroup: s.Chat.Server == types.GroupServer}}
	if err := c.cli.SendMediaRetryReceipt(ctx, info, key); err != nil {
		return "", err
	}
	select {
	case evt := <-answer:
		notice, err := whatsmeow.DecryptMediaRetryNotification(evt, key)
		if err != nil {
			return "", err
		} else if notice.GetResult() != waMmsRetry.MediaRetryNotification_SUCCESS {
			return "", whatsmeow.ErrMediaNotAvailableOnPhone
		}
		return notice.GetDirectPath(), nil
	case <-time.After(45 * time.Second):
		return "", whatsmeow.ErrMediaNotAvailableOnPhone
	case <-ctx.Done():
		return "", ctx.Err()
	}
}

// DownloadAvatar saves the small profile picture of a person or group.
func (c *Client) DownloadAvatar(id, target string) error {
	jid, err := parse(id)
	if err != nil {
		return err
	}
	ctx, cancel := c.request()
	defer cancel()
	info, err := c.cli.GetProfilePictureInfo(ctx, jid, &whatsmeow.GetProfilePictureParams{Preview: true})
	if errors.Is(err, whatsmeow.ErrProfilePictureNotSet) || errors.Is(err, whatsmeow.ErrProfilePictureUnauthorized) || err == nil && (info == nil || info.URL == "") {
		return errors.New("not_found: no profile picture")
	} else if err != nil {
		return c.apiError(err)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, info.URL, nil)
	if err != nil {
		return c.apiError(err)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return c.apiError(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return errors.New("network: the picture can't be downloaded")
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, 5<<20))
	if err == nil {
		err = os.WriteFile(target, data, 0o600)
	}
	return c.apiError(err)
}

// Logout removes this app from the account's linked devices.
func (c *Client) Logout() error {
	ctx, cancel := c.request()
	defer cancel()
	var err error
	if c.Linked() {
		if !c.cli.IsLoggedIn() {
			c.Connect()
			c.cli.WaitForConnection(10 * time.Second)
		}
		err = c.apiError(c.cli.Logout(ctx))
	}
	c.Disconnect()
	return err
}
