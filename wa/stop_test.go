package wa

import (
	"strings"
	"testing"
	"time"

	waAdv "go.mau.fi/whatsmeow/proto/waAdv"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
)

type rec struct{ got []string }

func (r *rec) OnEvent(s string) { r.got = append(r.got, s) }

func TestStopSurvivesRestartAndNetworkChange(t *testing.T) {
	r := &rec{}
	if err := Start(t.TempDir(), r); err != nil {
		t.Fatal(err)
	}
	id := types.NewADJID("15550100", 0, 3)
	d := client.Store
	d.ID = &id
	d.Account = &waAdv.ADVSignedDeviceIdentity{Details: []byte{1}, AccountSignature: make([]byte, 64),
		AccountSignatureKey: make([]byte, 32), DeviceSignature: make([]byte, 64)}
	if err := container.PutDevice(ctx, d); err != nil {
		t.Fatal(err)
	}
	for _, e := range []any{&events.TemporaryBan{}, &events.ClientOutdated{}, &events.StreamReplaced{},
		&events.ConnectFailure{}, &events.StreamError{Code: "429"}} {
		clearStop()
		handle(e)
		if stopReason() == "" {
			t.Fatalf("%T did not stop", e)
		}
	}
	r.got = nil
	handle(&events.Disconnected{})
	SetNetwork("wifi")
	if err := newClient(); err != nil {
		t.Fatal(err)
	}
	time.Sleep(time.Second)
	all := strings.Join(r.got, " ")
	if strings.Contains(all, "connecting") || strings.Contains(all, "disconnected") || !strings.Contains(all, `"stopped"`) {
		t.Fatal(all)
	}
	if client.IsConnected() {
		t.Fatal("connected while stopped")
	}
}
