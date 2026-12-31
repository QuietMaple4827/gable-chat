package wa

import (
	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

// reaction passes on an emoji put on, or taken off, a message. It reports true if evt was one.
func reaction(c *whatsmeow.Client, evt *events.Message, chat types.JID) bool {
	r := evt.Message.GetReactionMessage()
	if evt.Message.GetEncReactionMessage() != nil {
		inner, err := c.DecryptReaction(ctx, evt)
		if err != nil {
			return true
		}
		// The encrypted form leaves the target message outside the envelope.
		inner.Key = evt.Message.GetEncReactionMessage().GetTargetMessageKey()
		r = inner
	}
	if r == nil {
		return false
	}
	info := evt.Info
	who := canonical(c, info.Sender, info.SenderAlt).String()
	if info.IsFromMe {
		who = "me"
	}
	emit(m{"t": "reaction", "id": chat.String(), "mid": r.GetKey().GetID(), "sender": who,
		"emoji": r.GetText(), "mine": info.IsFromMe})
	return true
}

// React puts an emoji on a message, or removes yours if emoji is empty.
// sender is who wrote that message: empty for your own.
func React(chat, sender, id, emoji string) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil {
		return
	}
	from := types.EmptyJID
	if sender != "" {
		if from, err = types.ParseJID(sender); err != nil {
			return
		}
	}
	go func() {
		if _, err := c.SendMessage(ctx, jid, c.BuildReaction(jid, from, id, emoji)); err != nil {
			fail("WhatsApp could not react: " + err.Error())
			return
		}
		emit(m{"t": "reaction", "id": chat, "mid": id, "sender": "me", "emoji": emoji, "mine": true})
	}()
}
