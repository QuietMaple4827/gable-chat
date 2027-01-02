package wa

// Replies: a message that quotes an earlier one.

import (
	"go.mau.fi/whatsmeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

// quoteOf is what msg says about the message it quotes, or nil.
func quoteOf(msg *waE2E.Message) *waE2E.ContextInfo {
	var info *waE2E.ContextInfo
	switch {
	case msg.GetExtendedTextMessage() != nil:
		info = msg.GetExtendedTextMessage().GetContextInfo()
	case msg.GetAudioMessage() != nil:
		info = msg.GetAudioMessage().GetContextInfo()
	case pollOf(msg) != nil:
		info = pollOf(msg).GetContextInfo()
	case msg.GetImageMessage() != nil:
		info = msg.GetImageMessage().GetContextInfo()
	case videoOf(msg) != nil:
		info = videoOf(msg).GetContextInfo()
	}
	return info
}

// replyOf returns the words of the message msg quotes, or "" if it quotes none.
func replyOf(msg *waE2E.Message) string {
	info := quoteOf(msg)
	if info.GetQuotedMessage() == nil {
		return ""
	}
	return textOf(info.GetQuotedMessage())
}

// replyIDOf is which message that was, so it can be jumped to.
func replyIDOf(msg *waE2E.Message) string {
	return quoteOf(msg).GetStanzaID()
}

// SendReply sends text quoting message id. sender is who wrote that one, empty for yourself.
func SendReply(chat, text, id, sender, quoted string, expiry int) {
	c := current()
	if c == nil || c.Store.ID == nil {
		return
	}
	if sender == "" {
		sender = c.Store.ID.ToNonAD().String()
	}
	info := &waE2E.ContextInfo{StanzaID: proto.String(id), Participant: proto.String(sender),
		QuotedMessage: &waE2E.Message{Conversation: proto.String(quoted)}}
	if expiry > 0 {
		info.Expiration = proto.Uint32(uint32(expiry))
	}
	go send(c, chat, &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
		Text: proto.String(text), ContextInfo: info}}, text, "", expiry)
}
