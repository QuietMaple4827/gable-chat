package wa

import (
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"google.golang.org/protobuf/proto"
)

// Edit changes the words of one of your own recent messages for everyone in the chat.
func Edit(chat, id, text string, expiry int) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil {
		return
	}
	msg := &waE2E.Message{Conversation: proto.String(text)}
	if expiry > 0 {
		msg = &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
			Text: proto.String(text), ContextInfo: timer(expiry)}}
	}
	go func() {
		if _, err := c.SendMessage(ctx, jid, c.BuildEdit(jid, id, msg)); err != nil {
			fail("WhatsApp did not edit the message: " + err.Error())
			return
		}
		emit(m{"t": "edit", "id": chat, "mid": id, "text": text})
	}()
}
