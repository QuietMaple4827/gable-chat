package wa

import (
	"testing"

	"go.mau.fi/whatsmeow/proto/waE2E"
	"google.golang.org/protobuf/proto"
)

func TestBusinessTemplateIsReadable(t *testing.T) {
	msg := &waE2E.Message{TemplateMessage: &waE2E.TemplateMessage{
		HydratedTemplate: &waE2E.TemplateMessage_HydratedFourRowTemplate{
			HydratedContentText: proto.String("Time to check in."),
			HydratedButtons: []*waE2E.HydratedTemplateButton{{
				HydratedButton: &waE2E.HydratedTemplateButton_UrlButton{
					UrlButton: &waE2E.HydratedTemplateButton_HydratedURLButton{
						DisplayText: proto.String("Check in"), URL: proto.String("https://example.com/c")}}}},
		}}}
	want := "Time to check in.\n\nCheck in: https://example.com/c"
	if got := textOf(msg); got != want {
		t.Fatalf("%q", got)
	}
}

func TestHDCopyIsNotASecondMessage(t *testing.T) {
	msg := &waE2E.Message{AssociatedChildMessage: &waE2E.FutureProofMessage{
		Message: &waE2E.Message{ImageMessage: &waE2E.ImageMessage{}}}}
	if got := textOf(msg); got != "" {
		t.Fatalf("%q", got)
	}
}
