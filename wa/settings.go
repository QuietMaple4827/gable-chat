package wa

import (
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/types"
)

// settings reads a chat's archive and mute flags. WhatsApp may file them under either
// of the chat's two addresses, so look at both.
func settings(c *whatsmeow.Client, chat types.JID) (archived, muted bool) {
	targets := []types.JID{chat}
	if lid, err := c.Store.LIDs.GetLIDForPN(ctx, chat); err == nil && !lid.IsEmpty() {
		targets = append(targets, lid)
	}
	for _, target := range targets {
		s, err := c.Store.ChatSettings.GetChatSettings(ctx, target)
		if err == nil && s.Found {
			archived = archived || s.Archived
			muted = muted || s.MutedUntil.After(time.Now())
		}
	}
	return
}

func muted(c *whatsmeow.Client, chat types.JID) bool {
	_, on := settings(c, chat)
	return on
}

// Archived reports whether a chat is archived in WhatsApp.
func Archived(chat string) bool {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || c.Store.ID == nil || err != nil {
		return false
	}
	on, _ := settings(c, jid)
	return on
}
