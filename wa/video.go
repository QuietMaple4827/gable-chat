package wa

import (
	"os"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

// The largest video handled without asking.
const maxVideo = 64 << 20

// videoOf returns a message's video, round "video notes" included.
func videoOf(msg *waE2E.Message) *waE2E.VideoMessage {
	if v := msg.GetVideoMessage(); v != nil {
		return v
	}
	return msg.GetPtvMessage()
}

func downloadVideo(c *whatsmeow.Client, v *waE2E.VideoMessage, chat, id, path string) {
	f, err := os.OpenFile(path, os.O_CREATE|os.O_TRUNC|os.O_RDWR, 0o600)
	if err != nil {
		fail("Could not save a video")
		return
	}
	err = c.DownloadToFile(ctx, v, f)
	if closeErr := f.Close(); err != nil || closeErr != nil {
		_ = os.Remove(path)
		fail("Could not download a video")
		return
	}
	emit(m{"t": "photo", "id": chat, "mid": id, "path": path, "name": "whatsapp-" + id + ".mp4", "save": true})
}

// SendVideo uploads and sends an MP4 file with its preview picture.
func SendVideo(chat, path, thumbPath string, width, height, seconds, expiry int, caption string) {
	c := current()
	go func() {
		data, err := os.ReadFile(path)
		if err != nil {
			fail("Could not read the video")
			return
		}
		up, err := c.Upload(ctx, data, whatsmeow.MediaVideo)
		if err != nil {
			fail("Could not upload: " + err.Error())
			return
		}
		thumb, _ := os.ReadFile(thumbPath)
		send(c, chat, &waE2E.Message{VideoMessage: &waE2E.VideoMessage{
			URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey,
			Mimetype: proto.String("video/mp4"), FileEncSHA256: up.FileEncSHA256,
			FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Width: proto.Uint32(uint32(width)), Height: proto.Uint32(uint32(height)),
			Seconds: proto.Uint32(uint32(seconds)), JPEGThumbnail: thumb,
			ContextInfo: timer(expiry), Caption: proto.String(caption),
		}}, caption, path, expiry)
	}()
}
