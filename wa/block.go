package wa

import (
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

// Block blocks or unblocks a person on the account itself, as the official app would.
func Block(chat string, on bool) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil || jid.Server == types.GroupServer {
		fail("Could not change that block in WhatsApp")
		return
	}
	action := events.BlocklistChangeActionUnblock
	if on {
		action = events.BlocklistChangeActionBlock
	}
	go func() {
		if _, err := c.UpdateBlocklist(ctx, jid, action, ""); err != nil {
			fail("WhatsApp did not change the block: " + err.Error())
			return
		}
		emit(m{"t": "blocked", "id": chat, "on": on})
	}()
}
