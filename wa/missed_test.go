package wa

import "testing"

func TestCallText(t *testing.T) {
	for _, c := range []struct {
		reason string
		video  bool
		want   string
	}{
		{"timeout", false, "Missed voice call"},
		{"ended", true, "Missed video call"},
		{"accepted_elsewhere", false, "Voice call"},
		{"rejected_elsewhere", true, "Declined video call"},
		{"", false, "Incoming voice call"},
	} {
		if got := callText(c.reason, c.video); got != c.want {
			t.Errorf("%q: %q", c.reason, got)
		}
	}
}
