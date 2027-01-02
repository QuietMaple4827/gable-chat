package wa

import (
	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

// change applies deletions, edits and timer changes. It reports true if msg was one.
//
// WhatsApp cannot see inside messages, so it cannot check that someone editing or deleting
// one is its author. Who asked is passed on, and it is checked against what is stored.
func change(c *whatsmeow.Client, evt *events.Message, chat types.JID, msg *waE2E.Message) bool {
	p := msg.GetProtocolMessage()
	if p == nil {
		return false
	}
	info := evt.Info
	note := func(kind string) m {
		return m{"t": kind, "id": chat.String(), "mid": p.GetKey().GetID(), "by": askedBy(c, info),
			"mine": info.IsFromMe, "admin": false}
	}
	switch p.GetType() {
	case waE2E.ProtocolMessage_REVOKE:
		revoke := note("revoke")
		// A group's admins may delete other people's messages.
		if info.IsGroup && info.Edit == types.EditAttributeAdminRevoke {
			go func() {
				revoke["admin"] = isAdmin(c, info)
				emit(revoke)
			}()
		} else {
			emit(revoke)
		}
	case waE2E.ProtocolMessage_MESSAGE_EDIT:
		if text := textOf(p.GetEditedMessage()); text != "" {
			edit := note("edit")
			edit["text"] = text
			emit(edit)
		}
	case waE2E.ProtocolMessage_LIMIT_SHARING:
		emit(m{"t": "privacy", "id": chat.String(), "on": p.GetLimitSharing().GetSharingLimited()})
	case waE2E.ProtocolMessage_EPHEMERAL_SETTING:
		emit(m{"t": "expiry", "id": chat.String(), "seconds": p.GetEphemeralExpiration()})
	}
	return true
}

// askedBy lists the addresses the sender goes by, as a message's author may be stored as any.
func askedBy(c *whatsmeow.Client, info types.MessageInfo) string {
	by := info.Sender.ToNonAD().String() + " " + canonical(c, info.Sender, info.SenderAlt).String()
	if !info.SenderAlt.IsEmpty() {
		by += " " + info.SenderAlt.ToNonAD().String()
	}
	return by
}

func isAdmin(c *whatsmeow.Client, info types.MessageInfo) bool {
	group, err := c.GetGroupInfo(ctx, info.Chat)
	if err != nil {
		return false
	}
	return adminAmong(group.Participants, info.Sender, info.SenderAlt)
}

func adminAmong(people []types.GroupParticipant, who ...types.JID) bool {
	for _, p := range people {
		if !p.IsAdmin && !p.IsSuperAdmin {
			continue
		}
		for _, w := range who {
			if w.IsEmpty() {
				continue
			}
			for _, j := range []types.JID{p.JID, p.PhoneNumber, p.LID} {
				if j.User == w.User && j.Server == w.Server {
					return true
				}
			}
		}
	}
	return false
}
