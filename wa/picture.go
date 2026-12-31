package wa

import (
	"io"
	"net/http"
	"os"
	"sync"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/types"
)

type pictureWant struct{ chat, path string }

var (
	pictureQueue = make(chan pictureWant, 500)
	pictureStart sync.Once
)

// Picture fetches a chat's small profile picture into path and reports it. Requests are taken one
// at a time and spaced out, so a long chat list doesn't arrive at WhatsApp as a burst. An empty
// file means there is none to show.
func Picture(chat, path string) {
	pictureStart.Do(func() {
		go func() {
			for want := range pictureQueue {
				fetchPicture(want)
				time.Sleep(1500 * time.Millisecond)
			}
		}()
	})
	select {
	case pictureQueue <- pictureWant{chat, path}:
	default:
	}
}

func fetchPicture(want pictureWant) {
	c := current()
	jid, err := types.ParseJID(want.chat)
	if c == nil || err != nil || !c.IsLoggedIn() {
		return
	}
	info, err := c.GetProfilePictureInfo(ctx, jid, &whatsmeow.GetProfilePictureParams{Preview: true})
	var data []byte
	if err == nil && info != nil {
		client := &http.Client{Timeout: 20 * time.Second}
		resp, err := client.Get(info.URL)
		if err != nil {
			return
		}
		defer resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return
		}
		data, err = io.ReadAll(io.LimitReader(resp.Body, 2<<20))
		if err != nil {
			return
		}
	}
	if os.WriteFile(want.path, data, 0o600) == nil {
		emit(m{"t": "avatar", "id": want.chat})
	}
}
