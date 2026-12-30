package wacore

import (
	"math"
	"strings"
	"testing"
	"time"

	"github.com/hui3412/unfeed/core/meowcaller"
	"github.com/hui3412/unfeed/core/meowcaller/mlow"
)

type earphone struct{ got []byte }

func (e *earphone) Play(pcm []byte) { e.got = append(e.got, pcm...) }

func TestCallsAreOffUntilTurnedOn(t *testing.T) {
	c, _ := linked(t)
	if err := c.StartCall(ana.String()); err == nil || !strings.HasPrefix(err.Error(), "refused") {
		t.Fatal("a call must not be possible before EnableCalls:", err)
	}
	c.Hear(make([]byte, 64)) // must not crash
	if err := c.HangUp("x"); err != nil {
		t.Fatal(err)
	}
	// Fails when whatsmeow changes the part that calls hook into.
	if err := c.EnableCalls(&earphone{}); err != nil {
		t.Fatal(err)
	}
	if err := c.StartCall(group.String()); err == nil || !strings.HasPrefix(err.Error(), "refused") {
		t.Fatal("groups can't be called:", err)
	}
	if err := c.StartCall(ana.String()); err == nil || !strings.HasPrefix(err.Error(), "network") {
		t.Fatal("not connected:", err)
	}
	if err := c.AnswerCall("gone"); err == nil || !strings.HasPrefix(err.Error(), "not_found") {
		t.Fatal(err)
	}
	if !c.calls.reserve() || c.calls.reserve() {
		t.Fatal("exactly one call at a time")
	}
}

func TestMicrophoneNeverLagsBehind(t *testing.T) {
	m := &micSource{}
	if f, err := m.ReadFrame(); f != nil || err != nil {
		t.Fatal("nothing recorded yet means silence, not the end")
	}
	m.add(toPCM(make([]float32, 16000)))
	loud := make([]float32, meowcaller.FrameSamples)
	for i := range loud {
		loud[i] = 0.5
	}
	m.add(toPCM(loud))
	frames := 0
	var last []float32
	for f, _ := m.ReadFrame(); f != nil; f, _ = m.ReadFrame() {
		frames, last = frames+1, f
	}
	if frames != 4 || math.Abs(float64(last[0]-0.5)) > 0.001 {
		t.Fatalf("%d frames, last %v", frames, last[0])
	}
	if p := toPCM([]float32{2, -2, 0}); p[0] != 0xff || p[1] != 0x7f || p[2] != 0x00 || p[3] != 0x80 || p[4] != 0 {
		t.Fatal("too loud sound must be cut off, not wrap around", p)
	}
}

// A real recording through the call's sound format and back.
func TestVoiceSurvivesTheCall(t *testing.T) {
	src, err := meowcaller.MP3File("../../app/src/main/res/raw/demo_voice.mp3")
	if err != nil {
		t.Fatal(err)
	}
	enc, dec := mlow.NewMlowEncoder(), mlow.NewMlowDecoder()
	var in, out []float32
	bytes, slowest, begin := 0, time.Duration(0), time.Now()
	for {
		f, err := src.ReadFrame()
		if err != nil {
			break
		}
		t0 := time.Now()
		p, err := enc.Encode(f)
		if err != nil {
			t.Fatal(err)
		}
		out = append(out, dec.Decode(p)...)
		slowest = max(slowest, time.Since(t0))
		in, bytes = append(in, f...), bytes+len(p)
	}
	took := time.Since(begin)
	// The codec doesn't keep the exact wave, so compare how loud each 20 ms is, at the best delay.
	loudness := func(x []float32) (l []float64) {
		for i := 0; i+320 <= len(x); i += 320 {
			s := 0.0
			for _, v := range x[i : i+320] {
				s += float64(v * v)
			}
			l = append(l, math.Sqrt(s/320))
		}
		return
	}
	a, b, best := loudness(in), loudness(out), 0.0
	for d := 0; d < 6; d++ {
		n := min(len(a), len(b)-d)
		var ma, mb, ab, aa, bb float64
		for i := 0; i < n; i++ {
			ma, mb = ma+a[i]/float64(n), mb+b[i+d]/float64(n)
		}
		for i := 0; i < n; i++ {
			x, y := a[i]-ma, b[i+d]-mb
			ab, aa, bb = ab+x*y, aa+x*x, bb+y*y
		}
		best = max(best, ab/math.Sqrt(aa*bb))
	}
	seconds := float64(len(in)) / 16000
	t.Logf("%.1f s of speech, %d bits/s, likeness %.3f, %.1fx faster than live, slowest 60 ms frame took %v", seconds, int(float64(bytes*8)/seconds), best, seconds/took.Seconds(), slowest)
	if best < 0.9 {
		t.Fatalf("the voice doesn't come back: %.3f", best)
	}
}
