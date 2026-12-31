package wa

// Passes the library's warnings and errors to the app's log. Long digit runs are masked so phone numbers never reach the file.

import (
	"fmt"
	"regexp"

	waLog "go.mau.fi/whatsmeow/util/log"
)

var digits = regexp.MustCompile(`[0-9]{6,}`)

type testLog struct{ module string }

func (l testLog) write(level, msg string, args []any) {
	text := digits.ReplaceAllString(fmt.Sprintf(msg, args...), "#")
	if len(text) > 200 {
		text = text[:200]
	}
	note("lib " + l.module + " " + level + ": " + text)
}

func (l testLog) Warnf(msg string, args ...any)  { l.write("warn", msg, args) }
func (l testLog) Errorf(msg string, args ...any) { l.write("error", msg, args) }
func (l testLog) Infof(msg string, args ...any)  {}
func (l testLog) Debugf(msg string, args ...any) {}
func (l testLog) Sub(module string) waLog.Logger { return testLog{l.module + "/" + module} }
