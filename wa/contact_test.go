package wa

import "testing"

func TestContactCard(t *testing.T) {
	card := "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Sam Example\r\nitem1.TEL;waid=15550100:+1 555 0100\r\nEMAIL:sam@example.com\r\nEND:VCARD"
	want := "Contact: Sam Example\n+1 555 0100\nsam@example.com"
	if got := contactText("Sam Example", card); got != want {
		t.Fatalf("%q", got)
	}
}
