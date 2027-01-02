package wa

import (
	"encoding/base64"
	"encoding/hex"
	"strings"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"google.golang.org/protobuf/proto"
)

func pollOf(msg *waE2E.Message) *waE2E.PollCreationMessage {
	for _, p := range []*waE2E.PollCreationMessage{msg.GetPollCreationMessage(),
		msg.GetPollCreationMessageV2(), msg.GetPollCreationMessageV3(), msg.GetPollCreationMessageV5()} {
		if p != nil {
			return p
		}
	}
	return nil
}

// extraOf is what a message shows besides words: a poll, or the preview of a link as it
// arrived inside the message. Nothing is fetched for either.
func extraOf(msg *waE2E.Message) map[string]any {
	if p := pollOf(msg); p != nil {
		var names []string
		for _, o := range p.GetOptions() {
			names = append(names, o.GetOptionName())
		}
		var hashes []string
		for _, h := range whatsmeow.HashPollOptions(names) {
			hashes = append(hashes, hex.EncodeToString(h))
		}
		return m{"poll": m{"options": names, "hashes": hashes, "many": p.GetSelectableOptionsCount() != 1}}
	}
	if t := msg.GetExtendedTextMessage(); t.GetTitle() != "" {
		return m{"link": m{"title": t.GetTitle(), "about": t.GetDescription(),
			"thumb": base64.StdEncoding.EncodeToString(t.GetJPEGThumbnail())}}
	}
	return nil
}

// vote passes on a poll vote. It reports true if evt was one.
func vote(c *whatsmeow.Client, evt *events.Message, chat types.JID) bool {
	update := evt.Message.GetPollUpdateMessage()
	if update == nil {
		return false
	}
	v, err := c.DecryptPollVote(ctx, evt)
	if err != nil {
		note("a poll vote could not be read")
		return true
	}
	hashes := []string{}
	for _, h := range v.GetSelectedOptions() {
		hashes = append(hashes, hex.EncodeToString(h))
	}
	voter := canonical(c, evt.Info.Sender, evt.Info.SenderAlt).String()
	if evt.Info.IsFromMe {
		voter = "me"
	}
	emit(m{"t": "vote", "id": chat.String(), "mid": update.GetPollCreationMessageKey().GetID(),
		"voter": voter, "choices": strings.Join(hashes, " ")})
	return true
}

// Vote sets your choices on a poll; options is one name per line, empty to take the vote back.
func Vote(chat, id, sender string, mine bool, options string) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil || c.Store.ID == nil {
		fail("Could not vote")
		return
	}
	from := c.Store.ID.ToNonAD()
	if !mine {
		if from, err = types.ParseJID(sender); err != nil {
			fail("Could not vote")
			return
		}
	}
	names := []string{}
	if options != "" {
		names = strings.Split(options, "\n")
	}
	go func() {
		info := &types.MessageInfo{ID: id, MessageSource: types.MessageSource{
			Chat: jid, Sender: from, IsFromMe: mine, IsGroup: jid.Server == types.GroupServer}}
		msg, err := c.BuildPollVote(ctx, info, names)
		if err == nil {
			_, err = c.SendMessage(ctx, jid, msg)
		}
		if err != nil {
			fail("WhatsApp did not take the vote: " + err.Error())
			return
		}
		var hashes []string
		for _, h := range whatsmeow.HashPollOptions(names) {
			hashes = append(hashes, hex.EncodeToString(h))
		}
		emit(m{"t": "vote", "id": chat, "mid": id, "voter": "me", "choices": strings.Join(hashes, " ")})
	}()
}

// mentionNames puts names where a message has "@" followed by someone's number.
func mentionNames(c *whatsmeow.Client, msg *waE2E.Message, text string) string {
	for _, raw := range quoteOf(msg).GetMentionedJID() {
		jid, err := types.ParseJID(raw)
		if err != nil {
			continue
		}
		who := canonical(c, jid, types.JID{})
		text = strings.ReplaceAll(text, "@"+jid.User, "@"+name(c, who, ""))
	}
	return text
}

// Members lists who is in a group, for mentioning them.
func Members(chat string) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil {
		return
	}
	go func() {
		group, err := c.GetGroupInfo(ctx, jid)
		if err != nil {
			return
		}
		list := []m{}
		for _, p := range group.Participants {
			if c.Store.ID != nil && (p.JID.User == c.Store.ID.User || p.JID.User == c.Store.GetLID().User) {
				continue
			}
			who := canonical(c, p.JID, p.PhoneNumber)
			list = append(list, m{"id": p.JID.ToNonAD().String(), "name": name(c, who, p.DisplayName)})
		}
		emit(m{"t": "members", "id": chat, "list": list})
	}()
}

// SendMention sends text naming people; who is their addresses, separated by spaces, and the
// text holds "@" and the user part of each.
func SendMention(chat, text, who string, expiry int) {
	c := current()
	info := &waE2E.ContextInfo{MentionedJID: strings.Fields(who)}
	if expiry > 0 {
		info.Expiration = proto.Uint32(uint32(expiry))
	}
	go send(c, chat, &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
		Text: proto.String(text), ContextInfo: info}}, text, "", expiry)
}
