package wa

import (
	"time"

	"go.mau.fi/whatsmeow/appstate"
	"go.mau.fi/whatsmeow/proto/waCommon"
	"go.mau.fi/whatsmeow/types"
	"google.golang.org/protobuf/proto"
)

// DeleteChat removes a one-to-one chat from this account's own devices, the phone
// included. The other person keeps their copy. Media files on the phone are kept.
func DeleteChat(chat, lastID string, lastFromMe bool, lastTimestamp int64) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil || jid.Server == types.GroupServer {
		fail("Could not delete that chat in WhatsApp")
		return
	}
	go func() {
		// WhatsApp may file the chat under either of its two addresses, so name both.
		targets := []types.JID{jid}
		if lid, err := c.Store.LIDs.GetLIDForPN(ctx, jid); err == nil && !lid.IsEmpty() {
			targets = append(targets, lid)
		}
		for _, target := range targets {
			var key *waCommon.MessageKey
			if lastID != "" {
				key = &waCommon.MessageKey{RemoteJID: proto.String(target.String()),
					FromMe: proto.Bool(lastFromMe), ID: proto.String(lastID)}
			}
			patch := appstate.BuildDeleteChat(target, time.Unix(lastTimestamp, 0), key, false)
			if err := c.SendAppState(ctx, patch); err != nil {
				fail("WhatsApp did not delete the chat: " + err.Error())
				return
			}
		}
		emit(m{"t": "deleted", "id": chat})
	}()
}

// Revoke deletes one of your own messages for everyone in the chat.
func Revoke(chat, id string) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil {
		return
	}
	go func() {
		if _, err := c.SendMessage(ctx, jid, c.BuildRevoke(jid, types.EmptyJID, id)); err != nil {
			fail("WhatsApp did not delete the message: " + err.Error())
			return
		}
		emit(m{"t": "revoke", "id": chat, "mid": id})
	}()
}
