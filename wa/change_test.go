package wa

import (
	"testing"

	"go.mau.fi/whatsmeow/types"
)

func TestOnlyAdminsCount(t *testing.T) {
	boss := types.NewJID("111", types.DefaultUserServer)
	other := types.NewJID("222", types.DefaultUserServer)
	people := []types.GroupParticipant{{JID: boss, IsAdmin: true}, {JID: other}}
	if !adminAmong(people, boss) || adminAmong(people, other) || adminAmong(people, types.JID{}) {
		t.Fatal("wrong admin answer")
	}
}
