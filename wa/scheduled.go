package wa

// WhatsApp delivers a scheduled message straight away, encrypted, and releases the
// key at the scheduled time. Hold it until then, on disk so a restart keeps it.

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"google.golang.org/protobuf/proto"
)

type held struct {
	Info    types.MessageInfo
	Payload []byte
}

var (
	heldDir    string
	revealKeys = map[string][]byte{} // keys that arrived before their message
)

func heldPath(revealID string) string {
	sum := sha256.Sum256([]byte(revealID))
	return filepath.Join(heldDir, hex.EncodeToString(sum[:]))
}

// hold takes a locked message. It reports false if evt is an ordinary one.
func hold(c *whatsmeow.Client, evt *events.Message) bool {
	locked := evt.Message.GetConditionalRevealMessage()
	if locked == nil {
		return false
	}
	id := locked.GetRevealKeyID()
	payload, err := proto.Marshal(locked)
	if err != nil {
		return true
	}
	data, err := json.Marshal(held{evt.Info, payload})
	if err != nil || os.WriteFile(heldPath(id), data, 0o600) != nil {
		fail("Could not keep a scheduled message")
		return true
	}
	note("scheduled message received, locked")
	if s := evt.Info.MsgMetaInfo.ScheduledMessage; s != nil && len(s.RevealKey) == 32 {
		reveal(c, id, s.RevealKey, s.ScheduledTimestamp)
	} else if key := revealKeys[id]; key != nil {
		reveal(c, id, key, evt.Info.Timestamp)
	}
	return true
}

func reveal(c *whatsmeow.Client, id string, key []byte, due time.Time) {
	data, err := os.ReadFile(heldPath(id))
	if err != nil {
		revealKeys[id] = key
		note("key for a scheduled message arrived, message not held")
		return
	}
	var h held
	var locked waE2E.ConditionalRevealMessage
	if json.Unmarshal(data, &h) != nil || proto.Unmarshal(h.Payload, &locked) != nil {
		return
	}
	inner, err := whatsmeow.DecryptConditionalRevealMessage(&locked, key)
	if err != nil {
		fail("Could not unlock a scheduled message")
		return
	}
	_ = os.Remove(heldPath(id))
	delete(revealKeys, id)
	if !due.IsZero() && due.Unix() > 0 {
		h.Info.Timestamp = due
	}
	note("scheduled message unlocked")
	handleMessage(c, (&events.Message{Info: h.Info, RawMessage: inner}).UnwrapRaw(), true)
}

func cancelHeld(id string) { _ = os.Remove(heldPath(id)) }
