package wa

import (
	"path/filepath"
	"testing"
	"time"
)

func TestBlockedChatStaysBlockedUntilAllowed(t *testing.T) {
	aiFile = filepath.Join(t.TempDir(), "ai.json")
	listener = &rec{}
	blockForAI("a", 100)
	if !aiBlocked("a") {
		t.Fatal("not blocked")
	}
	AllowAI("a")
	blockForAI("a", 100) // old history must not block it again
	blockForAI("a", 0)   // nor being a member of the group still
	if aiBlocked("a") {
		t.Fatal("blocked again by something old")
	}
	blockForAI("a", time.Now().Unix()+10)
	if !aiBlocked("a") {
		t.Fatal("newer AI use missed")
	}
}
