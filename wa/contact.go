package wa

import (
	"strings"

	"go.mau.fi/whatsmeow/proto/waE2E"
)

// contactText is a shared contact card: the name, then each number and address on the card.
func contactText(name, vcard string) string {
	parts := []string{"Contact: " + name}
	for _, line := range strings.Split(vcard, "\n") {
		key, value, ok := strings.Cut(strings.TrimSpace(line), ":")
		if !ok || value == "" {
			continue
		}
		// A property may be grouped ("item1.TEL") and carry options ("TEL;waid=123").
		key, _, _ = strings.Cut(strings.ToUpper(key), ";")
		key = key[strings.LastIndex(key, ".")+1:]
		if key == "TEL" || key == "EMAIL" {
			parts = append(parts, value)
		}
	}
	return strings.Join(parts, "\n")
}

func contactsText(cards []*waE2E.ContactMessage) string {
	var all []string
	for _, c := range cards {
		all = append(all, contactText(c.GetDisplayName(), c.GetVcard()))
	}
	return strings.Join(all, "\n\n")
}
