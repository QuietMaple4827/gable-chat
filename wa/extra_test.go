package wa

import (
	"testing"

	"go.mau.fi/whatsmeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

func TestPollIsReadable(t *testing.T) {
	msg := &waE2E.Message{PollCreationMessageV3: &waE2E.PollCreationMessage{
		Name:                   proto.String("Lunch?"),
		SelectableOptionsCount: proto.Uint32(1),
		Options:                []*waE2E.PollCreationMessage_Option{{OptionName: proto.String("Yes")}}}}
	if got := textOf(msg); got != "Poll: Lunch?" {
		t.Fatalf("%q", got)
	}
	poll := extraOf(msg)["poll"].(m)
	if poll["many"] != false || len(poll["hashes"].([]string)) != 1 {
		t.Fatal(poll)
	}
}
