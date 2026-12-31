package wa

import (
	"testing"

	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"google.golang.org/protobuf/proto"
)

func TestAIIsSpotted(t *testing.T) {
	person := types.NewJID("15550100", types.DefaultUserServer)
	from := func(sender types.JID, msg *waE2E.Message) *events.Message {
		e := &events.Message{Message: msg}
		e.Info.Chat, e.Info.Sender = person, sender
		return e
	}
	plain := &waE2E.Message{Conversation: proto.String("hello")}
	mention := &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
		Text:        proto.String("@ai help"),
		ContextInfo: &waE2E.ContextInfo{MentionedJID: []string{types.NewMetaAIJID.String()}}}}
	invoked := from(person, plain)
	invoked.IsBotInvoke = true
	if aiIn(from(person, plain)) {
		t.Fatal("an ordinary message was flagged")
	}
	for name, e := range map[string]*events.Message{"mention": from(person, mention),
		"reply from Muse": from(types.MuseJID, plain), "invoke": invoked} {
		if !aiIn(e) {
			t.Fatal(name + " was missed")
		}
	}
}

func TestOnlyThePersonWhoAskedIsNamed(t *testing.T) {
	person := types.NewJID("15550100", types.DefaultUserServer)
	e := &events.Message{Message: &waE2E.Message{Conversation: proto.String("x")}, IsBotInvoke: true}
	e.Info.Chat, e.Info.Sender = person, person
	if who, ok := personUsedAI(e); !ok || who != person {
		t.Fatal("their use was missed")
	}
	e.Info.IsFromMe = true
	if _, ok := personUsedAI(e); ok {
		t.Fatal("my own use named someone")
	}
	e.Info.IsFromMe, e.Info.Sender = false, types.MuseJID
	if _, ok := personUsedAI(e); ok {
		t.Fatal("the assistant's reply named someone")
	}
}
