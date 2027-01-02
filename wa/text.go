package wa

// Words for the kinds of message that aren't plain text: business messages with
// buttons, and attachments Gable can't open yet.

import (
	"encoding/json"
	"strings"

	"go.mau.fi/whatsmeow/proto/waE2E"
)

// lines joins the parts that aren't empty, with a blank line between them.
func lines(parts ...string) string {
	kept := []string{}
	for _, p := range parts {
		if p != "" {
			kept = append(kept, p)
		}
	}
	return strings.Join(kept, "\n\n")
}

// button shows what a button says, and where it goes if it is a link or a phone number.
func button(label, target string) string {
	switch {
	case label == "":
		return ""
	case target == "":
		return "[" + label + "]"
	}
	return label + ": " + target
}

func otherText(msg *waE2E.Message) string {
	switch {
	case pollOf(msg) != nil:
		return "Poll: " + pollOf(msg).GetName()
	case msg.GetContactMessage() != nil:
		c := msg.GetContactMessage()
		return contactText(c.GetDisplayName(), c.GetVcard())
	case msg.GetContactsArrayMessage() != nil:
		return contactsText(msg.GetContactsArrayMessage().GetContacts())
	case msg.GetTemplateMessage() != nil:
		t := msg.GetTemplateMessage()
		h := t.GetHydratedTemplate()
		if h == nil {
			h = t.GetHydratedFourRowTemplate()
		}
		if h == nil {
			return interactiveText(t.GetInteractiveMessageTemplate())
		}
		parts := []string{h.GetHydratedTitleText(), h.GetHydratedContentText(), h.GetHydratedFooterText()}
		for _, b := range h.GetHydratedButtons() {
			parts = append(parts,
				button(b.GetUrlButton().GetDisplayText(), b.GetUrlButton().GetURL()),
				button(b.GetCallButton().GetDisplayText(), b.GetCallButton().GetPhoneNumber()),
				button(b.GetQuickReplyButton().GetDisplayText(), ""))
		}
		return lines(parts...)
	case msg.GetInteractiveMessage() != nil:
		return interactiveText(msg.GetInteractiveMessage())
	case msg.GetButtonsMessage() != nil:
		b := msg.GetButtonsMessage()
		parts := []string{b.GetText(), b.GetContentText(), b.GetFooterText()}
		for _, x := range b.GetButtons() {
			parts = append(parts, button(x.GetButtonText().GetDisplayText(), ""))
		}
		return lines(parts...)
	case msg.GetListMessage() != nil:
		l := msg.GetListMessage()
		return lines(l.GetTitle(), l.GetDescription(), l.GetFooterText())
	case msg.GetHighlyStructuredMessage().GetHydratedHsm() != nil:
		return otherText(&waE2E.Message{TemplateMessage: msg.GetHighlyStructuredMessage().GetHydratedHsm()})
	case msg.GetTemplateButtonReplyMessage() != nil:
		return msg.GetTemplateButtonReplyMessage().GetSelectedDisplayText()
	case msg.GetButtonsResponseMessage() != nil:
		return msg.GetButtonsResponseMessage().GetSelectedDisplayText()
	case msg.GetListResponseMessage() != nil:
		return msg.GetListResponseMessage().GetTitle()
	case msg.GetInteractiveResponseMessage() != nil:
		return msg.GetInteractiveResponseMessage().GetBody().GetText()
	case msg.GetAudioMessage() != nil:
		return "Voice message"
	case msg.GetDocumentMessage() != nil:
		return lines("[document: open WhatsApp] "+msg.GetDocumentMessage().GetFileName(),
			msg.GetDocumentMessage().GetCaption())
	case msg.GetStickerMessage() != nil:
		return "[sticker]"
	case msg.GetLocationMessage() != nil, msg.GetLiveLocationMessage() != nil:
		return "[location: open WhatsApp]"
	case msg.GetContactMessage() != nil:
		return "[contact] " + msg.GetContactMessage().GetDisplayName()
	case msg.GetContactsArrayMessage() != nil:
		return "[contacts: open WhatsApp]"
	case msg.GetPollCreationMessage() != nil:
		return "[poll: open WhatsApp] " + msg.GetPollCreationMessage().GetName()
	case msg.GetPollCreationMessageV3() != nil:
		return "[poll: open WhatsApp] " + msg.GetPollCreationMessageV3().GetName()
	}
	return ""
}

func interactiveText(i *waE2E.InteractiveMessage) string {
	if i == nil {
		return ""
	}
	parts := []string{i.GetHeader().GetTitle(), i.GetBody().GetText(), i.GetFooter().GetText()}
	for _, b := range i.GetNativeFlowMessage().GetButtons() {
		var p struct {
			Text  string `json:"display_text"`
			URL   string `json:"url"`
			Phone string `json:"phone_number"`
		}
		if json.Unmarshal([]byte(b.GetButtonParamsJSON()), &p) == nil {
			parts = append(parts, button(p.Text, p.URL+p.Phone))
		}
	}
	return lines(parts...)
}
