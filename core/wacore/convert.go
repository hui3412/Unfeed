package wacore

import (
	"encoding/base64"
	"strings"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"

	"github.com/hui3412/unfeed/core/igcore"
)

// media is what all of WhatsApp's file messages have in common.
type media interface {
	whatsmeow.DownloadableMessage
	GetMimetype() string
}

func firstOf(values ...string) string {
	for _, v := range values {
		if v != "" {
			return v
		}
	}
	return ""
}

func mediaOf(m *waE2E.Message) media {
	switch {
	case m.GetImageMessage() != nil:
		return m.GetImageMessage()
	case m.GetInstantImageMessage() != nil:
		return m.GetInstantImageMessage()
	case m.GetVideoMessage() != nil:
		return m.GetVideoMessage()
	case m.GetPtvMessage() != nil:
		return m.GetPtvMessage()
	case m.GetInstantVideoMessage() != nil:
		return m.GetInstantVideoMessage()
	case m.GetAudioMessage() != nil:
		return m.GetAudioMessage()
	case m.GetDocumentMessage() != nil:
		return m.GetDocumentMessage()
	case m.GetStickerMessage() != nil:
		return m.GetStickerMessage()
	}
	return nil
}

func setDirectPath(m *waE2E.Message, path string) {
	switch f := mediaOf(m).(type) {
	case *waE2E.ImageMessage:
		f.DirectPath = &path
	case *waE2E.VideoMessage:
		f.DirectPath = &path
	case *waE2E.AudioMessage:
		f.DirectPath = &path
	case *waE2E.DocumentMessage:
		f.DirectPath = &path
	case *waE2E.StickerMessage:
		f.DirectPath = &path
	}
}

func contextOf(m *waE2E.Message) *waE2E.ContextInfo {
	for _, c := range []interface{ GetContextInfo() *waE2E.ContextInfo }{
		m.GetExtendedTextMessage(), m.GetImageMessage(), m.GetVideoMessage(), m.GetPtvMessage(), m.GetAudioMessage(), m.GetDocumentMessage(),
		m.GetStickerMessage(), m.GetContactMessage(), m.GetLocationMessage(), m.GetLiveLocationMessage(), m.GetContactsArrayMessage(),
		m.GetGroupInviteMessage(), m.GetPollCreationMessage(), m.GetPollCreationMessageV2(), m.GetPollCreationMessageV3(),
	} {
		if info := c.GetContextInfo(); info != nil { // the getters accept nil
			return info
		}
	}
	return nil
}

func isViewOnce(m *waE2E.Message) bool {
	return m.GetViewOnceMessage() != nil || m.GetViewOnceMessageV2() != nil || m.GetViewOnceMessageV2Extension() != nil ||
		m.GetImageMessage().GetViewOnce() || m.GetVideoMessage().GetViewOnce() || m.GetAudioMessage().GetViewOnce() || m.GetExtendedTextMessage().GetViewOnce()
}

func preview(jpeg []byte) string {
	if len(jpeg) == 0 || len(jpeg) > 60_000 {
		return ""
	}
	return "data:image/jpeg;base64," + base64.StdEncoding.EncodeToString(jpeg)
}

// fill sets kind, text and files of out. It returns false for messages that aren't meant to be seen, like key exchanges.
func fill(out *igcore.Message, m *waE2E.Message) bool {
	out.Kind = "text"
	link := "wa:" + out.ID
	file := func(a *igcore.Attachment, caption string) {
		a.URL, out.Kind, out.Text = link, "media", caption
		out.Attachments = []*igcore.Attachment{a}
	}
	video := func(v *waE2E.VideoMessage) {
		file(&igcore.Attachment{Kind: "video", Preview: preview(v.GetJPEGThumbnail()), Width: int(v.GetWidth()), Height: int(v.GetHeight()), DurationMS: int(v.GetSeconds()) * 1000}, v.GetCaption())
	}
	image := func(i *waE2E.ImageMessage) {
		file(&igcore.Attachment{Kind: "image", Preview: preview(i.GetJPEGThumbnail()), Width: int(i.GetWidth()), Height: int(i.GetHeight())}, i.GetCaption())
	}
	switch {
	case isViewOnce(m):
		out.Kind = "viewonce" // never expose the file: the sender asked for it to be seen once
	case m.GetConversation() != "":
		out.Text = m.GetConversation()
	case m.GetExtendedTextMessage() != nil:
		out.Text = m.GetExtendedTextMessage().GetText()
	case m.GetImageMessage() != nil:
		image(m.GetImageMessage())
	case m.GetInstantImageMessage() != nil:
		image(m.GetInstantImageMessage())
	case m.GetVideoMessage() != nil:
		video(m.GetVideoMessage())
	case m.GetPtvMessage() != nil:
		video(m.GetPtvMessage())
	case m.GetInstantVideoMessage() != nil:
		video(m.GetInstantVideoMessage())
	case m.GetAudioMessage() != nil:
		a := m.GetAudioMessage()
		att := &igcore.Attachment{Kind: "audio", DurationMS: int(a.GetSeconds()) * 1000}
		for _, w := range a.GetWaveform() {
			att.Waveform = append(att.Waveform, float64(w)/100)
		}
		file(att, "")
	case m.GetDocumentMessage() != nil:
		d := m.GetDocumentMessage()
		file(&igcore.Attachment{Kind: "file", Name: firstOf(d.GetFileName(), d.GetTitle())}, d.GetCaption())
	case m.GetStickerMessage() != nil:
		s := m.GetStickerMessage()
		if s.GetIsLottie() {
			out.Text = firstOf(s.GetEmojis(), "Sticker")
		} else {
			file(&igcore.Attachment{Kind: "sticker", Width: int(s.GetWidth()), Height: int(s.GetHeight())}, "")
		}
	case m.GetContactMessage() != nil:
		out.Text = "👤 " + contactCard(m.GetContactMessage())
	case m.GetContactsArrayMessage() != nil:
		var cards []string
		for _, c := range m.GetContactsArrayMessage().GetContacts() {
			cards = append(cards, contactCard(c))
		}
		out.Text = "👤 " + strings.Join(cards, "\n👤 ")
	case m.GetLocationMessage() != nil:
		l := m.GetLocationMessage()
		out.Text = place(l.GetName(), l.GetDegreesLatitude(), l.GetDegreesLongitude())
	case m.GetLiveLocationMessage() != nil:
		l := m.GetLiveLocationMessage()
		out.Text = place("Live location. Open WhatsApp to follow it.", l.GetDegreesLatitude(), l.GetDegreesLongitude())
	case m.GetGroupInviteMessage() != nil:
		out.Text = "Invitation to the group " + m.GetGroupInviteMessage().GetGroupName() + ". Open WhatsApp to join."
	case pollOf(m) != nil:
		p := pollOf(m)
		out.Text = "📊 " + p.GetName()
		for _, o := range p.GetOptions() {
			out.Text += "\n• " + o.GetOptionName()
		}
		out.Text += "\nOpen WhatsApp to vote."
	case m.GetEventMessage() != nil:
		out.Text = "📅 " + m.GetEventMessage().GetName() + "\n" + m.GetEventMessage().GetDescription()
	case m.GetButtonsMessage() != nil:
		out.Text = firstOf(m.GetButtonsMessage().GetContentText(), m.GetButtonsMessage().GetText())
	case m.GetButtonsResponseMessage() != nil:
		out.Text = m.GetButtonsResponseMessage().GetSelectedDisplayText()
	case m.GetListMessage() != nil:
		out.Text = m.GetListMessage().GetDescription()
	case m.GetListResponseMessage() != nil:
		out.Text = m.GetListResponseMessage().GetTitle()
	case m.GetTemplateMessage() != nil:
		out.Text = m.GetTemplateMessage().GetHydratedTemplate().GetHydratedContentText()
	case m.GetInteractiveMessage() != nil:
		out.Text = m.GetInteractiveMessage().GetBody().GetText()
	case m.GetAlbumMessage() != nil:
		return false // its photos arrive as messages of their own
	case nothingToSee(m):
		return false
	}
	if out.Kind == "text" && out.Text == "" {
		out.Kind = "unsupported"
	}
	if c := contextOf(m); c != nil {
		out.Forwarded = c.GetIsForwarded()
	}
	return true
}

func pollOf(m *waE2E.Message) *waE2E.PollCreationMessage {
	for _, p := range []*waE2E.PollCreationMessage{m.GetPollCreationMessage(), m.GetPollCreationMessageV2(), m.GetPollCreationMessageV3(), m.GetPollCreationMessageV5(), m.GetPollCreationMessageV6()} {
		if p != nil {
			return p
		}
	}
	return nil
}

// nothingToSee is true for messages between apps: keys, poll votes, settings.
func nothingToSee(m *waE2E.Message) bool {
	return m == nil || m.GetProtocolMessage() != nil || m.GetReactionMessage() != nil || m.GetEncReactionMessage() != nil || m.GetPollUpdateMessage() != nil ||
		m.GetKeepInChatMessage() != nil || m.GetPinInChatMessage() != nil || m.GetSecretEncryptedMessage() != nil || m.GetEncEventResponseMessage() != nil ||
		m.GetStickerSyncRmrMessage() != nil || m.GetMessageHistoryNotice() != nil || m.GetMessageHistoryBundle() != nil || m.GetPlaceholderMessage() != nil || m.GetCall() != nil ||
		(m.GetSenderKeyDistributionMessage() != nil && m.GetConversation() == "" && mediaOf(m) == nil && m.GetExtendedTextMessage() == nil)
}

func contactCard(c *waE2E.ContactMessage) string {
	text := c.GetDisplayName()
	for _, line := range strings.Split(strings.ReplaceAll(c.GetVcard(), "\r", ""), "\n") {
		if name, number, ok := strings.Cut(line, ":"); ok && strings.Contains(strings.ToUpper(name), "TEL") {
			text += "\n" + number
		}
	}
	return text
}

// describe is the short text shown above a reply.
func describe(m *waE2E.Message) string {
	var out igcore.Message
	if m == nil || !fill(&out, m) {
		return ""
	}
	if out.Kind == "viewonce" {
		return "View-once photo or video"
	}
	if out.Text == "" && len(out.Attachments) > 0 {
		return map[string]string{"image": "Photo", "video": "Video", "audio": "Voice message", "file": "File", "sticker": "Sticker"}[out.Attachments[0].Kind]
	}
	return out.Text
}
