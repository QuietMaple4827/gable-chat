package wa

// Spotting Meta's AI (Meta AI or Muse) in a chat, so the app can keep it out of the list.
// Only what WhatsApp sends to this device can be seen: the assistant's own chat, someone
// calling it into a chat, its replies, and it being a member of a group.

import (
	"encoding/json"
	"os"
	"sync"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

func aiIn(evt *events.Message) bool {
	msg := evt.Message
	if evt.Info.Chat.IsBot() || evt.Info.Sender.IsBot() || evt.IsBotInvoke ||
		msg.GetBotGroupParticipantMessage() != nil {
		return true
	}
	for _, info := range [][]string{
		msg.GetExtendedTextMessage().GetContextInfo().GetMentionedJID(),
		msg.GetImageMessage().GetContextInfo().GetMentionedJID(),
		videoOf(msg).GetContextInfo().GetMentionedJID(),
	} {
		if anyBot(info) {
			return true
		}
	}
	return false
}

func anyBot(ids []string) bool {
	for _, id := range ids {
		if jid, err := types.ParseJID(id); err == nil && jid.IsBot() {
			return true
		}
	}
	return false
}

func botAmong(jids []types.JID) bool {
	for _, j := range jids {
		if j.IsBot() {
			return true
		}
	}
	return false
}

// Chats where AI showed up are dropped here, before anything is stored or downloaded.
// In the file, 0 means blocked, and a time means you let the chat back in then: only AI
// showing up after that blocks it again.

var (
	aiFile string
	aiLock sync.Mutex
)

func aiList() map[string]int64 {
	list := map[string]int64{}
	if b, err := os.ReadFile(aiFile); err == nil {
		_ = json.Unmarshal(b, &list)
	}
	return list
}

func aiSave(list map[string]int64) {
	b, err := json.Marshal(list)
	if err != nil || os.WriteFile(aiFile, b, 0o600) != nil {
		fail("Could not save the list of blocked chats")
	}
}

func aiBlocked(chat string) bool {
	aiLock.Lock()
	defer aiLock.Unlock()
	since, listed := aiList()[chat]
	return listed && since == 0
}

// blockForAI blocks chat because AI showed up at time at, or 0 for "it is a member".
func blockForAI(chat string, at int64) {
	aiLock.Lock()
	defer aiLock.Unlock()
	list := aiList()
	since, listed := list[chat]
	if listed && (since == 0 || at <= since) {
		return
	}
	list[chat] = 0
	aiSave(list)
	emit(m{"t": "ai", "id": chat})
}

// AllowAI lets a blocked chat back in, from now on.
func AllowAI(chat string) {
	aiLock.Lock()
	defer aiLock.Unlock()
	list := aiList()
	list[chat] = time.Now().Unix()
	aiSave(list)
}

// personUsedAI returns who the person behind this message is, if they called the AI in.
// Your own use, and the AI's replies (which don't say who asked), name nobody.
func personUsedAI(evt *events.Message) (types.JID, bool) {
	info := evt.Info
	if info.IsFromMe || info.Sender.IsBot() || info.Chat.IsBot() || !aiIn(evt) {
		return types.JID{}, false
	}
	return info.Sender, true
}

func reportAIUser(c *whatsmeow.Client, who, alt types.JID, push, chat string, at int64) {
	person := canonical(c, who, alt)
	phone := ""
	if person.Server == types.DefaultUserServer {
		phone = person.User
	}
	emit(m{"t": "aiuser", "id": chat, "who": person.String(), "name": name(c, person, push),
		"phone": phone, "ts": at})
}
