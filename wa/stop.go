package wa

// If WhatsApp refuses or replaces the connection, Gable stays away until the person
// says to try again, including after a restart or a change of network.

import (
	"errors"
	"os"
	"path/filepath"

	"go.mau.fi/whatsmeow"
)

var stopFile string

func stopReason() string {
	b, err := os.ReadFile(stopFile)
	if err != nil {
		return ""
	}
	if len(b) == 0 {
		return "refused"
	}
	return string(b)
}

func stop(c *whatsmeow.Client, reason string) {
	if err := os.WriteFile(stopFile, []byte(reason), 0o600); err != nil {
		fail("Could not save that WhatsApp is stopped")
	}
	state("stopped", reason)
	// Not from inside the event handler, which Disconnect can wait on.
	go c.Disconnect()
}

func clearStop() { _ = os.Remove(filepath.Clean(stopFile)) }

// Resume connects again after a stop, only because the person asked.
func Resume() {
	c := current()
	if c == nil || c.Store.ID == nil {
		return
	}
	clearStop()
	state("connecting", "")
	go func() {
		c.Disconnect()
		if err := c.Connect(); err != nil && !errors.Is(err, whatsmeow.ErrAlreadyConnected) {
			state("disconnected", err.Error())
		}
	}()
}
