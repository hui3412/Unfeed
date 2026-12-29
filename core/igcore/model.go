package igcore

import (
	"fmt"
	"net/url"
	"path"
	"regexp"
	"strconv"
	"strings"
	"time"

	"go.mau.fi/mautrix-meta/pkg/instameow/slidetypes"
	"go.mau.fi/mautrix-meta/pkg/messagix/responses"
)

// These types are the only thing the Android side ever sees. They are plain JSON,
// so a new version of mautrix-meta can change its own types without touching Kotlin.

type User struct {
	ID       string `json:"id"` // messaging ID, used as sender ID
	IGID     string `json:"igid"`
	Username string `json:"username"`
	Name     string `json:"name"`
	Avatar   string `json:"avatar,omitempty"`
	Verified bool   `json:"verified,omitempty"`
	// Unix seconds of the newest Story, 0 if there is none.
	StoryAt     int64 `json:"storyAt,omitempty"`
	StorySeenAt int64 `json:"storySeenAt,omitempty"`
}

type Attachment struct {
	Kind       string    `json:"kind"` // image, video, audio, gif, sticker, file
	ID         string    `json:"id,omitempty"`
	URL        string    `json:"url,omitempty"`
	Preview    string    `json:"preview,omitempty"`
	Width      int       `json:"width,omitempty"`
	Height     int       `json:"height,omitempty"`
	DurationMS int       `json:"durationMs,omitempty"`
	Waveform   []float64 `json:"waveform,omitempty"`
	Name       string    `json:"name,omitempty"`
}

type Share struct {
	Kind     string `json:"kind"` // reel, post, story, profile, link
	URL      string `json:"url,omitempty"`
	MediaID  string `json:"mediaId,omitempty"`
	Author   string `json:"author,omitempty"`
	Title    string `json:"title,omitempty"`
	Subtitle string `json:"subtitle,omitempty"`
	Preview  string `json:"preview,omitempty"`
	Width    int    `json:"width,omitempty"`
	Height   int    `json:"height,omitempty"`
}

type Reaction struct {
	SenderID string `json:"senderId"`
	Emoji    string `json:"emoji"`
}

type Reply struct {
	ID       string `json:"id"`
	SenderID string `json:"senderId,omitempty"`
	Text     string `json:"text,omitempty"`
}

type Message struct {
	ID             string        `json:"id"`
	ConversationID string        `json:"conversationId"`
	OTID           string        `json:"otid,omitempty"`
	SenderID       string        `json:"senderId"`
	Timestamp      int64         `json:"timestamp"`
	Kind           string        `json:"kind"` // text, media, share, viewonce, system, unsupported
	Text           string        `json:"text,omitempty"`
	Attachments    []*Attachment `json:"attachments,omitempty"`
	Share          *Share        `json:"share,omitempty"`
	Reactions      []Reaction    `json:"reactions,omitempty"`
	Reply          *Reply        `json:"reply,omitempty"`
	Edited         bool          `json:"edited,omitempty"`
	Forwarded      bool          `json:"forwarded,omitempty"`
	ExpiresAt      int64         `json:"expiresAt,omitempty"` // disappearing messages, in milliseconds
}

type Conversation struct {
	ID           string           `json:"id"`
	ThreadID     string           `json:"threadId"` // the "very long" ID used by typing, read and unsend
	Key          string           `json:"key"`
	Group        bool             `json:"group"`
	Title        string           `json:"title,omitempty"`
	Image        string           `json:"image,omitempty"`
	Users        []User           `json:"users"`
	LastActivity int64            `json:"lastActivity"`
	Unread       int              `json:"unread"`
	Muted        bool             `json:"muted,omitempty"`
	Pinned       bool             `json:"pinned,omitempty"`
	Request      bool             `json:"request,omitempty"`
	ReadUpTo     map[string]int64 `json:"readUpTo,omitempty"`
	Messages     []*Message       `json:"messages,omitempty"`
	Cursor       string           `json:"cursor,omitempty"`
	HasOlder     bool             `json:"hasOlder,omitempty"`
	// Partial means: fill in what the phone doesn't know yet, and keep the rest.
	Partial bool `json:"partial,omitempty"`
}

type MediaItem struct {
	Video      bool    `json:"video"`
	URL        string  `json:"url"`
	Preview    string  `json:"preview,omitempty"`
	Width      int     `json:"width,omitempty"`
	Height     int     `json:"height,omitempty"`
	Duration   float64 `json:"duration,omitempty"`
	MediaID    string  `json:"mediaId,omitempty"`
	TakenAt    int64   `json:"takenAt,omitempty"`
	ExpiringAt int64   `json:"expiringAt,omitempty"`
	Caption    string  `json:"caption,omitempty"`
}

type Post struct {
	Author       string       `json:"author,omitempty"`
	AuthorName   string       `json:"authorName,omitempty"`
	AuthorID     string       `json:"authorId,omitempty"`
	AuthorAvatar string       `json:"authorAvatar,omitempty"`
	Caption      string       `json:"caption,omitempty"`
	Code         string       `json:"code,omitempty"`
	Likes        int          `json:"likes,omitempty"`
	Comments     int          `json:"comments,omitempty"`
	Items        []*MediaItem `json:"items"`
}

func id(i int64) string { return strconv.FormatInt(i, 10) }

func millis(t time.Time) int64 {
	if t.IsZero() {
		return 0
	}
	return t.UnixMilli()
}

// Instagram's web JSON is loose about numbers and strings.
func anyFloat(v any) (float64, bool) {
	switch n := v.(type) {
	case float64:
		return n, true
	case int64:
		return float64(n), true
	case string:
		f, err := strconv.ParseFloat(n, 64)
		return f, err == nil
	case fmt.Stringer:
		f, err := strconv.ParseFloat(n.String(), 64)
		return f, err == nil
	}
	return 0, false
}

func convertUser(u *slidetypes.User) User {
	seen, _ := anyFloat(u.ReelMediaSeenTimestamp)
	return User{
		ID: id(u.InteropMessagingUserFBID), IGID: u.ID, Username: u.Username, Name: u.FullName,
		Avatar: u.ProfilePicURL, Verified: u.IsVerified,
		StoryAt: int64(u.LatestReelMedia), StorySeenAt: int64(seen),
	}
}

func convertConversation(t *slidetypes.ThreadInfo, self int64) *Conversation {
	c := &Conversation{
		ID: t.ID, ThreadID: t.ThreadID, Key: id(t.ThreadKey),
		Group: t.IsGroup || len(t.Users) > 1, Title: t.ThreadTitle, Image: t.ThreadImageURL,
		LastActivity: millis(t.LastActivityTimestampMS.Time),
		Muted:        t.IsMuted != nil && *t.IsMuted,
		Pinned:       t.IsPin != nil && *t.IsPin,
		Request:      t.SystemFolder == "PENDING" || t.SystemFolder == "SPAM",
		Users:        []User{},
		ReadUpTo:     map[string]int64{},
	}
	for _, u := range t.Users {
		if u != nil {
			c.Users = append(c.Users, convertUser(u))
		}
	}
	for _, r := range t.SlideReadReceipts {
		c.ReadUpTo[id(r.ParticipantFBID)] = millis(r.WatermarkTimestampMS.Time)
	}
	if t.SlideMessages != nil {
		for _, e := range t.SlideMessages.Edges {
			if e.Node != nil {
				c.Messages = append(c.Messages, convertMessage(e.Node, t.ID))
			}
		}
		c.Cursor, c.HasOlder = t.SlideMessages.PageInfo.EndCursor, t.SlideMessages.PageInfo.HasNextPage
	}
	read := c.ReadUpTo[id(self)]
	for _, m := range c.Messages {
		if m.SenderID != id(self) && m.Kind != "system" && m.Timestamp > read {
			c.Unread++
		}
	}
	if t.MarkedAsUnread && c.Unread == 0 {
		c.Unread = 1
	}
	return c
}

func convertAttachment(a *slidetypes.Attachment, kind string) *Attachment {
	if a == nil {
		return &Attachment{Kind: kind}
	}
	if kind == "" { // mixed albums: the preview differs from the file only for videos
		kind = "image"
		if a.DashManifest != "" || strings.Contains(strings.ToLower(a.Typename), "video") ||
			strings.Contains(a.AttachmentCDNURL, ".mp4") {
			kind = "video"
		}
	}
	return &Attachment{
		Kind: kind, ID: a.AttachmentFBID, URL: firstOf(a.AttachmentCDNURL, a.AttachmentCDNFallbackURL),
		Preview: firstOf(a.PreviewCDNURL, a.PreviewCDNFallbackURL), Width: a.PreviewWidth, Height: a.PreviewHeight,
	}
}

func firstOf(values ...string) string {
	for _, v := range values {
		if v != "" {
			return v
		}
	}
	return ""
}

func convertMessage(m *slidetypes.Message, conversationID string) *Message {
	out := &Message{
		ID: m.ID, ConversationID: conversationID, OTID: m.OfflineThreadingID, SenderID: id(m.SenderFBID),
		Timestamp: millis(m.TimestampMS.Time), Kind: "text", Text: m.TextBody,
		Edited: len(m.SlideEditHistory) > 0, Forwarded: m.IGDIsForwarded,
	}
	for _, r := range m.Reactions {
		if r != nil {
			out.Reactions = append(out.Reactions, Reaction{SenderID: id(r.SenderFBID), Emoji: r.Reaction})
		}
	}
	if r := m.RepliedToMessage; r != nil {
		out.Reply = &Reply{ID: r.ID, SenderID: id(r.SenderFBID), Text: replyText(r)}
	} else if m.RepliedToMessageID != "" {
		out.Reply = &Reply{ID: m.RepliedToMessageID}
	}
	media := func(list ...*Attachment) {
		out.Kind = "media"
		out.Attachments = append(out.Attachments, list...)
	}
	switch c := m.Content.Content.(type) {
	case *slidetypes.MessageContentText:
		out.Text = firstOf(c.TextBody, m.TextBody)
	case *slidetypes.MessageContentImage:
		for _, a := range c.Attachments {
			media(convertAttachment(a, "image"))
		}
	case *slidetypes.MessageContentVideo:
		for _, a := range c.Videos {
			media(convertAttachment(a, "video"))
		}
	case *slidetypes.MessageContentMultiMedia:
		for _, a := range c.Attachments {
			media(convertAttachment(a, ""))
		}
	case *slidetypes.MessageContentAudio:
		for _, a := range c.AudioAttachments {
			if a == nil {
				continue
			}
			att := &Attachment{Kind: "audio", ID: a.AttachmentFBID, URL: a.AttachmentCDNURL, DurationMS: a.PlayableDurationMS}
			for _, w := range a.WaveformData {
				if f, ok := anyFloat(w); ok {
					att.Waveform = append(att.Waveform, f)
				}
			}
			media(att)
		}
	case *slidetypes.MessageContentFile:
		a := convertAttachment(c.Attachment, "file")
		a.Name = c.FileName
		media(a)
	case *slidetypes.MessageContentAnimatedMedia:
		for _, a := range c.AnimatedMedia {
			if a != nil {
				media(&Attachment{Kind: "gif", URL: firstOf(a.AttachmentWebpURL, a.PreviewCDNURL), Preview: a.PreviewCDNURL,
					Width: a.PreviewWidth, Height: a.PreviewHeight, Name: a.AltText})
			}
		}
	case *slidetypes.MessageContentSticker:
		media(&Attachment{Kind: "sticker", URL: c.PreviewURL, Width: c.PreviewWidth, Height: c.PreviewHeight, Name: c.AltText})
	case *slidetypes.MessageContentRavenImage:
		if c.ViewMode == slidetypes.RavenViewModeKeepInChat {
			media(convertAttachment(c.Attachment, "image"))
		} else {
			out.Kind = "viewonce" // never expose the file: the sender asked for it to be seen once
		}
	case *slidetypes.MessageContentRavenVideo:
		if c.ViewMode == slidetypes.RavenViewModeKeepInChat {
			media(convertAttachment(c.Attachment, "video"))
		} else {
			out.Kind = "viewonce"
		}
	case *slidetypes.MessageContentXMA:
		out.Text = firstOf(c.XMATextBody, m.TextBody)
		if c.XMA != nil {
			out.Kind, out.Share = "share", convertShare(c.XMA)
		} else if out.Text == "" {
			out.Kind = "unsupported"
		}
	case *slidetypes.MessageContentMusicSticker:
		out.Kind = "share"
		out.Share = &Share{Kind: "link", URL: c.AttributionLink, Title: c.AudioTrack.Title, Subtitle: c.AudioTrack.DisplayArtist, Preview: c.PreviewURL}
	case *slidetypes.MessageContentAdminText:
		out.Kind = "system"
		var sb strings.Builder
		for _, f := range c.TextFragments {
			sb.WriteString(f.Plaintext)
		}
		out.Text = firstOf(sb.String(), m.TextBody, m.IGDSnippet)
	case *slidetypes.MessageContentPoll:
		out.Text = "📊 " + c.Question
	default:
		out.Text = firstOf(m.TextBody, m.IGDSnippet)
		if m.TextBody == "" {
			out.Kind = "unsupported"
		}
	}
	return out
}

func replyText(m *slidetypes.Message) string {
	if m.TextBody != "" {
		return m.TextBody
	}
	switch m.Content.Content.(type) {
	case *slidetypes.MessageContentImage, *slidetypes.MessageContentRavenImage:
		return "Photo"
	case *slidetypes.MessageContentVideo, *slidetypes.MessageContentRavenVideo:
		return "Video"
	case *slidetypes.MessageContentAudio:
		return "Voice message"
	case *slidetypes.MessageContentXMA:
		return "Shared post"
	}
	return m.IGDSnippet
}

// unwrapLink removes Instagram's l.instagram.com click tracker.
func unwrapLink(raw string) string {
	for range 3 {
		u, err := url.Parse(raw)
		if err != nil || (u.Host != "l.instagram.com" && u.Host != "l.facebook.com" && u.Host != "lm.facebook.com") {
			break
		}
		target := u.Query().Get("u")
		if target == "" {
			break
		}
		raw = target
	}
	return raw
}

func isInstagramHost(host string) bool {
	host = strings.ToLower(host)
	return host == "instagram.com" || strings.HasSuffix(host, ".instagram.com")
}

var postPath = regexp.MustCompile(`^/(?:[A-Za-z0-9._]+/)?(reel|reels|p|tv)/([A-Za-z0-9_-]+)`)
var storyPath = regexp.MustCompile(`^/stories/([A-Za-z0-9._]+)/(\d+)`)

func convertShare(x *slidetypes.XMAContent) *Share {
	s := &Share{
		Kind: "link", URL: unwrapLink(x.TargetURL), Author: x.HeaderTitleText,
		Title: firstOf(x.TitleText, x.XMATitle, x.CaptionBodyText), Subtitle: firstOf(x.SubtitleText, x.HeaderSubtitleText),
	}
	reel := false
	for _, p := range []*slidetypes.XMAPreviewImage{x.PreviewImage, x.XMAPreviewImage} {
		if p == nil {
			continue
		}
		reel = reel || p.PreviewImageDecorationType == "REEL"
		if s.Preview == "" {
			s.Preview, s.Width, s.Height = firstOf(p.URL, p.FallbackURL), p.Width, p.Height
		}
	}
	u, err := url.Parse(s.URL)
	if err != nil || (u.Scheme != "https" && u.Scheme != "http") {
		s.URL = "" // never hand the app a javascript:, intent: or file: link
		return s
	}
	if !isInstagramHost(u.Hostname()) {
		return s
	}
	if match := postPath.FindStringSubmatch(u.Path); match != nil {
		s.Kind, s.MediaID = "post", x.TargetID
		if reel || strings.HasPrefix(match[1], "reel") {
			s.Kind = "reel"
		}
	} else if storyPath.MatchString(u.Path) {
		s.Kind, s.MediaID = "story", path.Base(strings.TrimSuffix(u.Path, "/"))
	} else if name := strings.Trim(u.Path, "/"); name != "" && !strings.Contains(name, "/") {
		s.Kind = "profile"
		s.Author = firstOf(s.Author, name)
	}
	return s
}

const shortcodeAlphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

// mediaIDFromShortcode turns the code in a /reel/CODE/ link into the numeric media ID.
// Codes longer than 11 characters carry a private-link suffix that isn't part of the ID.
func mediaIDFromShortcode(code string) (string, bool) {
	if len(code) == 0 {
		return "", false
	}
	if len(code) > 11 {
		code = code[:11]
	}
	var n uint64
	for _, r := range code {
		i := strings.IndexRune(shortcodeAlphabet, r)
		if i < 0 {
			return "", false
		}
		n = n<<6 | uint64(i)
	}
	return strconv.FormatUint(n, 10), n != 0
}

func convertItem(it *responses.Items) *MediaItem {
	out := &MediaItem{Duration: it.VideoDuration, MediaID: it.Pk.String(), TakenAt: int64(it.TakenAt), Caption: it.Caption.Text}
	area := 0
	for _, i := range it.ImageVersions2.Candidates {
		if a := i.Width * i.Height; out.Preview == "" || a > area {
			area, out.Preview, out.Width, out.Height = a, i.URL, i.Width, i.Height
		}
	}
	out.URL, area = out.Preview, 0
	for _, v := range it.VideoVersions {
		if a := v.Width * v.Height; !out.Video || a > area {
			area, out.Video, out.URL, out.Width, out.Height = a, true, v.URL, v.Width, v.Height
		}
	}
	return out
}

func convertPost(it *responses.Items) *Post {
	p := &Post{
		Author: it.User.Username, AuthorName: it.User.FullName, AuthorID: firstOf(it.User.Pk.String(), it.User.PkID), AuthorAvatar: it.User.ProfilePicURL,
		Caption: it.Caption.Text, Code: it.Code, Likes: it.LikeCount, Comments: it.CommentCount, Items: []*MediaItem{},
	}
	if len(it.CarouselMedia) == 0 {
		p.Items = append(p.Items, convertItem(it))
	}
	for _, sub := range it.CarouselMedia {
		if sub != nil {
			p.Items = append(p.Items, convertItem(sub))
		}
	}
	return p
}
