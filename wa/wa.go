// Package wa is the WhatsApp connector, built on whatsmeow and called from Java.
// It never logs message text, numbers or codes.
package wa

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode"

	_ "github.com/mattn/go-sqlite3"
	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waCompanionReg"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/store"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	waLog "go.mau.fi/whatsmeow/util/log"
	_ "golang.org/x/mobile/bind"
	"google.golang.org/protobuf/proto"
)

// Listener receives events as JSON.
type Listener interface {
	OnEvent(json string)
}

var (
	mu        sync.Mutex
	client    *whatsmeow.Client
	container *sqlstore.Container
	listener  Listener
	tmpDir    string
	qrReady   chan struct{}
	ctx       = context.Background()
)

type m map[string]any

func emit(v m) {
	b, err := json.Marshal(v)
	if err == nil && listener != nil {
		listener.OnEvent(string(b))
	}
}

// note records what happened in the test log. Never pass it message content.
func note(text string) { emit(m{"t": "note", "text": text}) }

func state(s, detail string) { emit(m{"t": "state", "state": s, "detail": detail}) }
func fail(text string)       { emit(m{"t": "error", "text": text}) }

// Start opens the local database in dir and connects if already linked.
func Start(dir string, l Listener) error {
	mu.Lock()
	defer mu.Unlock()
	listener = l
	tmpDir = filepath.Join(dir, "media")
	if err := os.MkdirAll(tmpDir, 0o700); err != nil {
		return err
	}
	heldDir = filepath.Join(dir, "scheduled")
	if err := os.MkdirAll(heldDir, 0o700); err != nil {
		return err
	}
	stopFile = filepath.Join(dir, "stopped")
	aiFile = filepath.Join(dir, "ai.json")
	store.DeviceProps.Os = proto.String("Gable Chat")
	store.DeviceProps.PlatformType = waCompanionReg.DeviceProps_CHROME.Enum()
	var err error
	container, err = sqlstore.New(ctx, "sqlite3",
		"file:"+filepath.Join(dir, "wa.db")+"?_foreign_keys=on&_journal_mode=WAL&_busy_timeout=5000", waLog.Noop)
	if err != nil {
		return err
	}
	return newClient()
}

func newClient() error {
	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		return err
	}
	client = whatsmeow.NewClient(device, testLog{"Client"})
	client.InitialAutoReconnect = true
	client.AddEventHandler(handle)
	if client.Store.ID == nil {
		clearStop()
		state("unlinked", "")
		return nil
	}
	if why := stopReason(); why != "" {
		state("stopped", why)
		return nil
	}
	state("connecting", "")
	c := client
	go func() {
		if err := c.Connect(); err != nil {
			state("disconnected", err.Error())
		}
	}()
	return nil
}

// Pair asks WhatsApp for a code to type into the official app.
func Pair(phone string) {
	digits := strings.Map(func(r rune) rune {
		if unicode.IsDigit(r) {
			return r
		}
		return -1
	}, phone)
	mu.Lock()
	c := client
	ready := make(chan struct{}, 1)
	qrReady = ready
	mu.Unlock()
	go func() {
		if c == nil || c.Store.ID != nil {
			fail("Already linked")
			return
		}
		c.Disconnect()
		if err := c.Connect(); err != nil {
			fail("Could not connect: " + err.Error())
			return
		}
		select {
		case <-ready:
		case <-time.After(20 * time.Second):
			fail("WhatsApp did not answer")
			return
		}
		code, err := c.PairPhone(ctx, digits, true, whatsmeow.PairClientChrome, "Chrome (Linux)")
		if err != nil {
			fail("No code: " + err.Error())
			return
		}
		emit(m{"t": "paircode", "code": code})
	}()
}

// SetNetwork is told when the phone's connection changes.
func SetNetwork(kind string) {
	mu.Lock()
	c := client
	mu.Unlock()
	if c == nil || c.Store.ID == nil || kind == "networkTypeNone" || stopReason() != "" {
		return
	}
	go func() {
		if c.IsConnected() {
			c.ResetConnection()
		} else if err := c.Connect(); err != nil && !errors.Is(err, whatsmeow.ErrAlreadyConnected) {
			state("disconnected", err.Error())
		}
	}()
}

// canonical turns WhatsApp's two kinds of address into one chat ID (the phone number one).
func canonical(c *whatsmeow.Client, jid, alt types.JID) types.JID {
	jid = jid.ToNonAD()
	if jid.Server != types.HiddenUserServer {
		return jid
	}
	if alt.Server == types.DefaultUserServer {
		return alt.ToNonAD()
	}
	if pn, err := c.Store.LIDs.GetPNForLID(ctx, jid); err == nil && !pn.IsEmpty() {
		return pn.ToNonAD()
	}
	return jid
}

func name(c *whatsmeow.Client, jid types.JID, push string) string {
	if info, err := c.Store.Contacts.GetContact(ctx, jid); err == nil && info.Found {
		for _, n := range []string{info.FullName, info.PushName, info.BusinessName} {
			if n != "" {
				return n
			}
		}
	}
	if push != "" {
		return push
	}
	return "+" + jid.User
}

func textOf(msg *waE2E.Message) string {
	switch {
	// An extra copy of something already shown, such as the HD version of a photo, or the
	// wrapper around an album whose photos arrive one by one.
	case msg.GetAssociatedChildMessage() != nil, msg.GetAlbumMessage() != nil:
		return ""
	case msg.GetConversation() != "":
		return msg.GetConversation()
	case msg.GetExtendedTextMessage() != nil:
		return msg.GetExtendedTextMessage().GetText()
	case msg.GetImageMessage() != nil:
		return "[photo] " + msg.GetImageMessage().GetCaption()
	case videoOf(msg) != nil:
		return "[video] " + videoOf(msg).GetCaption()
	case msg.GetProtocolMessage() != nil, msg.GetReactionMessage() != nil,
		msg.GetSenderKeyDistributionMessage() != nil,
		msg.GetSecretEncryptedMessage() != nil:
		return ""
	}
	if text := otherText(msg); text != "" {
		return text
	}
	return "[not supported yet: open WhatsApp]"
}

func expiryOf(msg *waE2E.Message) uint32 {
	switch {
	case msg.GetExtendedTextMessage() != nil:
		return msg.GetExtendedTextMessage().GetContextInfo().GetExpiration()
	case msg.GetImageMessage() != nil:
		return msg.GetImageMessage().GetContextInfo().GetExpiration()
	case msg.GetAudioMessage() != nil:
		return msg.GetAudioMessage().GetContextInfo().GetExpiration()
	case videoOf(msg) != nil:
		return videoOf(msg).GetContextInfo().GetExpiration()
	}
	return 0
}

func handleMessage(c *whatsmeow.Client, evt *events.Message, live bool) {
	info := evt.Info
	if info.Chat.Server == types.BroadcastServer || info.Chat.Server == types.NewsletterServer {
		return
	}
	// Before anything is held, stored or downloaded.
	from := info.SenderAlt
	if info.IsFromMe {
		from = info.RecipientAlt
	}
	if info.IsGroup {
		from = types.JID{}
	}
	where := canonical(c, info.Chat, from).String()
	if aiIn(evt) {
		blockForAI(where, info.Timestamp.Unix())
	}
	// Named even once the chat is blocked, so a second person in a group is reported too.
	if who, ok := personUsedAI(evt); ok {
		reportAIUser(c, who, info.SenderAlt, info.PushName, where, info.Timestamp.Unix())
	}
	if aiBlocked(where) {
		return
	}
	if live && hold(c, evt) {
		return
	}
	alt := info.SenderAlt
	if info.IsFromMe {
		alt = info.RecipientAlt
	}
	if info.IsGroup {
		alt = types.JID{}
	}
	chat := canonical(c, info.Chat, alt)
	if change(c, evt, chat, evt.Message) {
		return
	}
	if evt.Message.GetSecretEncryptedMessage() != nil {
		if inner, err := c.DecryptSecretEncryptedMessage(ctx, evt); err == nil {
			change(c, evt, chat, inner)
		}
		return
	}
	if reaction(c, evt, chat) {
		return
	}
	if vote(c, evt, chat) {
		return
	}
	if limit := evt.Message.GetMessageContextInfo().GetLimitSharing(); limit != nil {
		emit(m{"t": "privacy", "id": chat.String(), "on": limit.GetSharingLimited()})
	}
	text := textOf(evt.Message)
	if evt.IsBotForwarded {
		text = "[Meta AI content, not shown]"
		evt.Message = &waE2E.Message{Conversation: proto.String(text)}
	}
	if text == "" || evt.Message.GetConditionalRevealMessage() != nil {
		return
	}
	sender := canonical(c, info.Sender, info.SenderAlt)
	chatName, senderName := "", ""
	if info.IsGroup {
		if !info.IsFromMe {
			senderName = name(c, sender, info.PushName)
		}
	} else {
		push := info.PushName
		if info.IsFromMe {
			push = ""
		}
		chatName = name(c, chat, push)
	}
	img := evt.Message.GetImageMessage()
	if img != nil {
		text = img.GetCaption()
	}
	video := videoOf(evt.Message)
	if video != nil {
		text = video.GetCaption()
	}
	voice := evt.Message.GetAudioMessage()
	if voice != nil {
		text = ""
	}
	text = mentionNames(c, evt.Message, text)
	emit(m{"t": "msg", "id": chat.String(), "mid": info.ID, "name": chatName, "group": info.IsGroup,
		"sender": info.Sender.ToNonAD().String(), "senderName": senderName, "out": info.IsFromMe,
		"ts": info.Timestamp.Unix(), "text": text, "photo": img != nil, "video": video != nil, "voice": voice != nil, "live": live, "extra": extraOf(evt.Message),
		"reply": replyOf(evt.Message), "replyId": replyIDOf(evt.Message), "expiry": expiryOf(evt.Message), "muted": muted(c, chat)})

	if live && video != nil && !info.IsFromMe && !evt.IsViewOnce && !evt.IsEphemeral &&
		video.GetFileLength() <= maxVideo {
		go downloadVideo(c, video, chat.String(), info.ID,
			filepath.Join(tmpDir, "whatsapp-"+filepath.Base(info.ID)+".mp4"))
	}

	// Kept inside Gable only, so disappearing chats are fine; view-once is not fetched.
	if live && voice != nil && !evt.IsViewOnce && voice.GetFileLength() <= maxVideo {
		go downloadVoice(c, voice, chat.String(), info.ID, tmpDir)
	}

	// View-once photos are never saved.
	if live && img != nil && !evt.IsViewOnce && !evt.IsEphemeral {
		go func() {
			data, err := c.Download(ctx, img)
			if err != nil {
				fail("Could not download a photo")
				return
			}
			file := "whatsapp-" + filepath.Base(info.ID)
			path := filepath.Join(tmpDir, file)
			if os.WriteFile(path, data, 0o600) == nil {
				emit(m{"t": "photo", "id": chat.String(), "mid": info.ID, "path": path,
					"name": file + ".jpg", "save": !info.IsFromMe})
			}
		}()
	}
}

func loadGroups(c *whatsmeow.Client) {
	groups, err := c.GetJoinedGroups(ctx)
	if err != nil {
		return
	}
	for _, g := range groups {
		if !g.IsParent {
			if aiBlocked(g.JID.String()) {
				continue
			}
			members := make([]types.JID, 0, len(g.Participants))
			for _, p := range g.Participants {
				members = append(members, p.JID)
			}
			emit(m{"t": "chat", "id": g.JID.String(), "name": g.Name, "group": true,
				"expiry": g.DisappearingTimer, "muted": muted(c, g.JID)})
			if botAmong(members) {
				blockForAI(g.JID.String(), 0)
			}
		}
	}
}

func handle(raw any) {
	mu.Lock()
	c := client
	mu.Unlock()
	calls(c, raw)
	switch evt := raw.(type) {
	case *events.QR:
		select {
		case qrReady <- struct{}{}:
		default:
		}
	case *events.PairSuccess:
		state("connecting", "linked")
	case *events.Connected:
		state("connected", "")
		go loadGroups(c)
	case *events.Disconnected:
		if stopReason() == "" {
			state("disconnected", "")
		}
	case *events.KeepAliveTimeout:
		if stopReason() == "" {
			state("disconnected", "not responding")
		}
	case *events.KeepAliveRestored:
		state("connected", "")
	case *events.TemporaryBan:
		stop(c, "temporary ban: "+evt.String())
	case *events.ConnectFailure:
		stop(c, "refused: "+evt.Reason.String())
	case *events.ClientOutdated:
		stop(c, "this version of Gable is too old for WhatsApp")
	case *events.StreamReplaced:
		stop(c, "connection replaced by another client")
	case *events.StreamError:
		if evt.Code == "429" {
			stop(c, "too many requests")
		}
	case *events.LoggedOut:
		state("loggedout", evt.Reason.String())
		go func() {
			mu.Lock()
			defer mu.Unlock()
			if err := newClient(); err != nil {
				fail("Restart the app to link again")
			}
		}()
	case *events.Archive:
		emit(m{"t": "archived", "id": canonical(c, evt.JID, types.JID{}).String(),
			"archived": evt.Action.GetArchived()})
	case *events.AppStateSyncComplete:
		// The phone's archive and mute settings have just arrived.
		emit(m{"t": "synced"})
	case *events.GroupInfo:
		if botAmong(evt.Join) {
			blockForAI(evt.JID.String(), time.Now().Unix())
			if evt.Sender != nil && !evt.Sender.IsBot() && c.Store.ID != nil &&
				evt.Sender.User != c.Store.ID.User && evt.Sender.User != c.Store.GetLID().User {
				alt := types.JID{}
				if evt.SenderPN != nil {
					alt = *evt.SenderPN
				}
				reportAIUser(c, *evt.Sender, alt, "", evt.JID.String(), time.Now().Unix())
			}
		}
		if evt.Name != nil {
			emit(m{"t": "chat", "id": evt.JID.String(), "name": evt.Name.Name, "group": true})
		}
	case *events.JoinedGroup:
		emit(m{"t": "chat", "id": evt.JID.String(), "name": evt.Name, "group": true})
	case *events.ScheduledMessageReveal:
		reveal(c, evt.RevealKeyID, evt.RevealKey, evt.ScheduledTimestamp.Time)
	case *events.ScheduledMessagePost:
		note("scheduled message status: " + evt.Status)
		if strings.Contains(strings.ToLower(evt.Status), "cancel") || strings.Contains(strings.ToLower(evt.Status), "revoke") {
			cancelHeld(evt.RevealKeyID)
		}
	case *events.Receipt:
		if evt.Type == types.ReceiptTypeReadSelf {
			emit(m{"t": "read", "id": canonical(c, evt.Chat, evt.SenderAlt).String()})
		}
	case *events.Message:
		handleMessage(c, evt, true)
	case *events.HistorySync:
		for _, conv := range evt.Data.GetConversations() {
			jid, err := types.ParseJID(conv.GetID())
			if err != nil {
				continue
			}
			list := conv.GetMessages()
			if len(list) > 20 {
				list = list[:20] // newest first
			}
			for _, h := range list {
				if msg, err := c.ParseWebMessage(jid, h.GetMessage()); err == nil {
					handleMessage(c, msg, false)
				}
			}
		}
	}
}

func current() *whatsmeow.Client {
	mu.Lock()
	defer mu.Unlock()
	return client
}

func send(c *whatsmeow.Client, chat string, msg *waE2E.Message, text, local string, expiry int) {
	jid, err := types.ParseJID(chat)
	if err != nil {
		fail("Bad chat")
		return
	}
	resp, err := c.SendMessage(ctx, jid, msg)
	if err != nil {
		fail("WhatsApp could not send: " + err.Error())
		return
	}
	emit(m{"t": "msg", "id": chat, "mid": resp.ID, "name": "", "group": jid.Server == types.GroupServer,
		"sender": "", "senderName": "", "out": true, "ts": resp.Timestamp.Unix(), "text": text,
		"photo": local != "" && msg.GetVideoMessage() == nil && msg.GetAudioMessage() == nil,
		"voice": msg.GetAudioMessage() != nil,
		"video": msg.GetVideoMessage() != nil, "local": local, "live": true, "reply": replyOf(msg), "replyId": replyIDOf(msg), "expiry": expiry, "muted": false})
}

func timer(expiry int) *waE2E.ContextInfo {
	if expiry <= 0 {
		return nil
	}
	return &waE2E.ContextInfo{Expiration: proto.Uint32(uint32(expiry))}
}

// SendText sends a message, with the chat's disappearing timer if it has one.
func SendText(chat, text string, expiry int) {
	msg := &waE2E.Message{Conversation: proto.String(text)}
	if expiry > 0 {
		msg = &waE2E.Message{ExtendedTextMessage: &waE2E.ExtendedTextMessage{
			Text: proto.String(text), ContextInfo: timer(expiry)}}
	}
	go send(current(), chat, msg, text, "", expiry)
}

// SendPhoto uploads and sends a JPEG file.
func SendPhoto(chat, path string, width, height, expiry int, caption string) {
	c := current()
	go func() {
		data, err := os.ReadFile(path)
		if err != nil {
			fail("Could not read the photo")
			return
		}
		up, err := c.Upload(ctx, data, whatsmeow.MediaImage)
		if err != nil {
			fail("Could not upload: " + err.Error())
			return
		}
		send(c, chat, &waE2E.Message{ImageMessage: &waE2E.ImageMessage{
			URL: &up.URL, DirectPath: &up.DirectPath, MediaKey: up.MediaKey,
			Mimetype: proto.String("image/jpeg"), FileEncSHA256: up.FileEncSHA256,
			FileSHA256: up.FileSHA256, FileLength: &up.FileLength,
			Width: proto.Uint32(uint32(width)), Height: proto.Uint32(uint32(height)),
			Caption: proto.String(caption), ContextInfo: timer(expiry),
		}}, caption, path, expiry)
	}()
}

// MarkRead marks messages from one sender, given as a comma-separated list, as read. The
// sender is told only if tell is set; otherwise only your own devices are.
func MarkRead(chat, sender, ids string, tell bool) {
	c := current()
	jid, err := types.ParseJID(chat)
	if c == nil || err != nil || ids == "" {
		return
	}
	from, _ := types.ParseJID(sender)
	go func() {
		var kind []types.ReceiptType
		if !tell {
			kind = []types.ReceiptType{types.ReceiptTypeReadSelf}
		}
		_ = c.MarkRead(ctx, strings.Split(ids, ","), time.Now(), jid, from, kind...)
	}()
}

// Contacts lists the address book synced from the phone's WhatsApp.
func Contacts() {
	c := current()
	if c == nil || c.Store.ID == nil {
		return
	}
	go func() {
		all, err := c.Store.Contacts.GetAllContacts(ctx)
		if err != nil {
			return
		}
		list := []m{}
		for jid, info := range all {
			label := info.FullName
			if label == "" {
				label = info.FirstName
			}
			if jid.Server == types.DefaultUserServer && label != "" {
				list = append(list, m{"id": jid.String(), "name": label, "phone": jid.User})
			}
		}
		emit(m{"t": "contacts", "list": list})
	}()
}

// CheckNumber asks whether one chosen contact is on WhatsApp.
func CheckNumber(phone string) {
	c := current()
	if c == nil || c.Store.ID == nil {
		return
	}
	go func() {
		res, err := c.IsOnWhatsApp(ctx, []string{"+" + phone})
		if err != nil || len(res) == 0 || !res[0].IsIn {
			return
		}
		emit(m{"t": "onwa", "phone": phone, "id": res[0].JID.ToNonAD().String()})
	}()
}
