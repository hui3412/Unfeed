package igcore

import (
	"encoding/json"
	"net/url"
)

func linkCode(link string) string {
	u, err := url.Parse(unwrapLink(link))
	if err != nil || !isInstagramHost(u.Hostname()) {
		return ""
	}
	if m := postPath.FindStringSubmatch(u.Path); m != nil {
		return m[2]
	}
	return ""
}

// InspectLink sorts a link found in a message: {"kind": "reel|post|story|profile|link", "url": "...", "mediaId": "..."}.
func InspectLink(link string) string {
	s := Share{Kind: "link", URL: unwrapLink(link)}
	u, err := url.Parse(s.URL)
	if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Hostname() == "" {
		s.URL = ""
	} else if isInstagramHost(u.Hostname()) {
		if m := postPath.FindStringSubmatch(u.Path); m != nil {
			s.Kind = "post"
			if m[1] == "reel" || m[1] == "reels" {
				s.Kind = "reel"
			}
			s.MediaID, _ = mediaIDFromShortcode(m[2])
		} else if m = storyPath.FindStringSubmatch(u.Path); m != nil {
			s.Kind, s.Author, s.MediaID = "story", m[1], m[2]
		}
	}
	data, _ := json.Marshal(s)
	return string(data)
}
