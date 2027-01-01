package wa

import (
	"os"
	"path/filepath"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

// downloadVoice fetches a voice note to play inside Gable. It never goes to the gallery.
func downloadVoice(c *whatsmeow.Client, a *waE2E.AudioMessage, chat, id, dir string) {
	data, err := c.Download(ctx, a)
	if err != nil {
		fail("Could not download a voice message")
		return
	}
	file := "whatsapp-" + filepath.Base(id) + ".ogg"
	path := filepath.Join(dir, file)
	if os.WriteFile(path, data, 0o600) == nil {
		emit(m{"t": "photo", "id": chat, "mid": id, "path": path, "name": file, "save": false, "voice": true})
	}
}

// SendVoice uploads and sends a recording made in Gable, an Ogg Opus file.
func SendVoice(chat, path string, seconds, expiry int) {
	c := current()
	if c == nil {
		return
	}
	go func() {
		data, err := os.ReadFile(path)
		if err != nil {
			fail("Could not read the recording")
			return
		}
		up, err := c.Upload(ctx, data, whatsmeow.MediaAudio)
		if err != nil {
			fail("Could not upload: " + err.Error())
			return
		}
		send(c, chat, &waE2E.Message{AudioMessage: &waE2E.AudioMessage{
			URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey,
			Mimetype: proto.String("audio/ogg; codecs=opus"), FileEncSHA256: up.FileEncSHA256,
			FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Seconds: proto.Uint32(uint32(seconds)), PTT: proto.Bool(true),
			ContextInfo: timer(expiry),
		}}, "", path, expiry)
	}()
}
