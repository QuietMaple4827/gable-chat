package wa

import (
	"time"

	"go.mau.fi/whatsmeow/types"
)

// SetTimer turns a chat's disappearing messages on or off in WhatsApp, for everyone in it.
func SetTimer(chat string, seconds int) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil {
		fail("Could not change that in WhatsApp")
		return
	}
	go func() {
		if err := c.SetDisappearingTimer(ctx, jid, time.Duration(seconds)*time.Second, time.Now()); err != nil {
			fail("WhatsApp did not change the timer: " + err.Error())
			return
		}
		emit(m{"t": "expiry", "id": chat, "seconds": seconds})
	}()
}
