package wa

import (
	"strings"
	"sync"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

// A call that rang and has not ended yet.
type ringing struct {
	meta  types.BasicCallMeta
	video bool
}

var (
	ringMu sync.Mutex
	rings  = map[string]ringing{}
)

// callText is what the chat says once a call is over.
// An empty reason means WhatsApp never said how it ended.
func callText(reason string, video bool) string {
	kind := "voice call"
	if video {
		kind = "video call"
	}
	switch reason {
	case "accepted_elsewhere":
		return strings.ToUpper(kind[:1]) + kind[1:]
	case "rejected_elsewhere":
		return "Declined " + kind
	case "":
		return "Incoming " + kind
	}
	return "Missed " + kind
}

func rang(c *whatsmeow.Client, meta types.BasicCallMeta, video bool) {
	if c.Store.ID != nil && (meta.CallCreator.User == c.Store.ID.User ||
		meta.CallCreator.User == c.Store.GetLID().User) {
		return
	}
	ringMu.Lock()
	rings[meta.CallID] = ringing{meta, video}
	ringMu.Unlock()
	time.AfterFunc(2*time.Minute, func() { callOver(c, meta.CallID, "") })
}

// callOver puts one line in the chat for a call that rang. Only the first ending counts.
func callOver(c *whatsmeow.Client, id, reason string) {
	ringMu.Lock()
	r, ok := rings[id]
	delete(rings, id)
	ringMu.Unlock()
	text := callText(reason, r.video)
	if !ok {
		return
	}
	group := !r.meta.GroupJID.IsEmpty()
	alt := r.meta.CallCreatorAlt
	chat := r.meta.GroupJID
	if !group {
		chat = canonical(c, r.meta.CallCreator.ToNonAD(), alt)
	}
	if aiBlocked(chat.String()) {
		return
	}
	chatName, senderName := "", ""
	if group {
		senderName = name(c, canonical(c, r.meta.CallCreator.ToNonAD(), alt), "")
	} else {
		chatName = name(c, chat, "")
	}
	emit(m{"t": "msg", "id": chat.String(), "mid": "call-" + id, "name": chatName, "group": group,
		"sender": r.meta.CallCreator.ToNonAD().String(), "senderName": senderName, "out": false,
		"ts": r.meta.Timestamp.Unix(), "text": text, "photo": false, "video": false,
		// Only a call nobody took is news.
		"live":  reason != "accepted_elsewhere" && reason != "rejected_elsewhere",
		"reply": "", "expiry": 0, "muted": muted(c, chat)})
}

// calls follows incoming calls, which WhatsApp does not send as messages.
func calls(c *whatsmeow.Client, raw any) {
	switch evt := raw.(type) {
	case *events.CallOffer:
		video := false
		if evt.Data != nil {
			_, video = evt.Data.GetOptionalChildByTag("video")
		}
		rang(c, evt.BasicCallMeta, video)
	case *events.CallOfferNotice:
		rang(c, evt.BasicCallMeta, evt.Media == "video")
	case *events.CallAccept:
		callOver(c, evt.CallID, "accepted_elsewhere")
	case *events.CallReject:
		callOver(c, evt.CallID, "rejected_elsewhere")
	case *events.CallTerminate:
		reason := evt.Reason
		if reason == "" {
			reason = "ended"
		}
		callOver(c, evt.CallID, reason)
	}
}
