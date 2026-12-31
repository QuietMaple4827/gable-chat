package wa

import (
	"os"
	"path/filepath"
)

// Unlink removes this linked device from the account and gets ready to link another.
func Unlink() {
	c := current()
	if c == nil || c.Store.ID == nil {
		return
	}
	go func() {
		if err := c.Logout(ctx); err != nil {
			fail("Could not unlink: " + err.Error())
			return
		}
		mu.Lock()
		defer mu.Unlock()
		// Scheduled messages still locked belong to the account just left.
		if held, err := filepath.Glob(filepath.Join(heldDir, "*")); err == nil {
			for _, f := range held {
				_ = os.Remove(f)
			}
		}
		clear(revealKeys)
		_ = os.Remove(aiFile)
		emit(m{"t": "removed"})
		if err := newClient(); err != nil {
			fail("Restart the app to link again")
		}
	}()
}
