package wacore

import (
	"encoding/binary"
	"errors"
	"sync"
	"time"

	"github.com/rs/zerolog"
	"go.mau.fi/whatsmeow/types"

	"github.com/hui3412/unfeed/core/meowcaller"
)

// Speaker plays the other person's voice: 16-bit little-endian mono samples at 16 kHz.
type Speaker interface {
	Play(pcm []byte)
}

// calls holds the one call that can exist at a time. Voice only, with one person.
type calls struct {
	client *meowcaller.Client

	lock    sync.Mutex
	busy    bool // from the first ring or dial to the end
	current *meowcaller.Call
	state   string
	mic     *micSource
	speaker Speaker
}

// EnableCalls lets this device make and receive calls. Without it, calls only ring on the person's other devices.
// It must be called before Connect.
func (c *Client) EnableCalls(speaker Speaker) error {
	k := &calls{speaker: speaker}
	k.client = meowcaller.NewClient(c.cli,
		meowcaller.WithLogger(zerolog.New(c.log).Level(zerolog.InfoLevel).With().Timestamp().Logger()),
		// Video and group calls keep ringing on the main phone only.
		meowcaller.WithOfferGate(func(o meowcaller.IncomingOffer) bool { return !o.Group && !o.Video && k.reserve() }),
	)
	if err := k.client.HookError(); err != nil {
		return errors.New("refused: calls don't work with this version")
	}
	k.client.OnIncomingCall(func(call *meowcaller.Call) { c.follow(k, call, true, c.norm(call.Peer()).String()) })
	c.calls = k
	return nil
}

func (k *calls) reserve() bool {
	k.lock.Lock()
	defer k.lock.Unlock()
	if k.busy {
		return false
	}
	k.busy = true
	// An offer that can't be read never becomes a call, so the reservation must not stay.
	time.AfterFunc(15*time.Second, func() {
		k.lock.Lock()
		defer k.lock.Unlock()
		if k.current == nil {
			k.busy = false
		}
	})
	return true
}

func (c *Client) follow(k *calls, call *meowcaller.Call, incoming bool, conversationID string) {
	mic := &micSource{}
	state := "calling"
	if incoming {
		state = "ringing"
	}
	k.lock.Lock()
	k.busy, k.current, k.state, k.mic = true, call, state, mic
	k.lock.Unlock()

	emit := func(state, reason string) {
		fields := map[string]any{"callId": call.ID(), "conversationId": conversationID, "incoming": incoming, "state": state, "reason": reason}
		_ = c.emit("call", fields)
	}
	advance := func(state string) {
		k.lock.Lock()
		again := k.current != call || k.state == state || k.state == "active"
		if !again {
			k.state = state
		}
		k.lock.Unlock()
		if !again {
			emit(state, "")
		}
	}
	emit(state, "")
	call.Receive(meowcaller.SinkFunc(func(samples []float32) { k.speaker.Play(toPCM(samples)) }))
	call.Play(mic)
	call.OnPeerAccept(func() { advance("connecting") })
	call.OnReady(func() { advance("active") })
	call.OnStateChange(func(p meowcaller.CallPhase) {
		switch p {
		case meowcaller.CallPhaseConnecting:
			advance("connecting")
		case meowcaller.CallPhaseActive:
			advance("active")
		}
	})
	var once sync.Once
	end := func(reason string) {
		once.Do(func() {
			k.lock.Lock()
			if k.current == call {
				k.busy, k.current, k.mic, k.state = false, nil, nil, ""
			}
			k.lock.Unlock()
			emit("ended", reason)
		})
	}
	call.OnEnd(end)
	if call.State() == meowcaller.CallPhaseEnded { // it was over before anyone listened
		end("")
		return
	}
	// WhatsApp stops ringing after about a minute. This also covers a lost "ended" message.
	time.AfterFunc(75*time.Second, func() {
		k.lock.Lock()
		waiting := k.current == call && k.state != "active"
		k.lock.Unlock()
		if waiting {
			_ = call.Hangup()
			end("timeout")
		}
	})
}

// StartCall rings the other person. Everything after that arrives as "call" events.
func (c *Client) StartCall(conversationID string) error {
	k := c.calls
	if k == nil {
		return errors.New("refused: calls are turned off")
	}
	jid, err := parse(conversationID)
	if err != nil {
		return err
	}
	if jid.Server == types.GroupServer {
		return errors.New("refused: groups can't be called")
	}
	if !c.cli.IsLoggedIn() {
		return errors.New("network: not connected")
	}
	if !k.reserve() {
		return errors.New("refused: there is already a call")
	}
	ctx, cancel := c.request()
	defer cancel()
	call, err := k.client.Call(ctx, jid.String())
	if err != nil {
		k.lock.Lock()
		if k.current == nil {
			k.busy = false
		}
		k.lock.Unlock()
		return c.apiError(err)
	}
	c.follow(k, call, false, conversationID)
	return nil
}

func (c *Client) call(id string) *meowcaller.Call {
	if c.calls == nil {
		return nil
	}
	c.calls.lock.Lock()
	defer c.calls.lock.Unlock()
	if c.calls.current != nil && c.calls.current.ID() == id {
		return c.calls.current
	}
	return nil
}

func (c *Client) AnswerCall(id string) error {
	call := c.call(id)
	if call == nil {
		return errors.New("not_found: the call has ended")
	}
	return c.apiError(call.Answer())
}

// HangUp ends a call, or declines it if it's still ringing here.
func (c *Client) HangUp(id string) error {
	call := c.call(id)
	if call == nil {
		return nil
	}
	c.calls.lock.Lock()
	ringing := c.calls.state == "ringing"
	c.calls.lock.Unlock()
	if ringing {
		return c.apiError(call.Reject())
	}
	return c.apiError(call.Hangup())
}

func (c *Client) MuteCall(id string, muted bool) error {
	if call := c.call(id); call != nil {
		return c.apiError(call.SetMuted(muted))
	}
	return nil
}

// Hear takes the microphone's samples, in the format Speaker gets.
func (c *Client) Hear(pcm []byte) {
	if c.calls == nil {
		return
	}
	c.calls.lock.Lock()
	mic := c.calls.mic
	c.calls.lock.Unlock()
	if mic != nil {
		mic.add(pcm)
	}
}

// micSource keeps the newest quarter of a second. Older sound would only make the call lag behind.
type micSource struct {
	lock    sync.Mutex
	samples []float32
}

const maxMic = meowcaller.FrameSamples * 4

func (m *micSource) add(pcm []byte) {
	m.lock.Lock()
	defer m.lock.Unlock()
	for i := 0; i+1 < len(pcm); i += 2 {
		m.samples = append(m.samples, float32(int16(binary.LittleEndian.Uint16(pcm[i:])))/32768)
	}
	if extra := len(m.samples) - maxMic; extra > 0 {
		m.samples = append([]float32(nil), m.samples[extra:]...)
	}
}

func (m *micSource) ReadFrame() ([]float32, error) {
	m.lock.Lock()
	defer m.lock.Unlock()
	if len(m.samples) < meowcaller.FrameSamples {
		return nil, nil // silence until there is a whole frame
	}
	frame := append([]float32(nil), m.samples[:meowcaller.FrameSamples]...)
	m.samples = append([]float32(nil), m.samples[meowcaller.FrameSamples:]...)
	return frame, nil
}

func (m *micSource) Close() error { return nil }

func toPCM(samples []float32) []byte {
	out := make([]byte, len(samples)*2)
	for i, s := range samples {
		v := int32(s * 32767)
		binary.LittleEndian.PutUint16(out[i*2:], uint16(int16(max(-32768, min(32767, v)))))
	}
	return out
}
