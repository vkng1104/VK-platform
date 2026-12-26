package auth

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"math/big"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

var testNow = time.Date(2026, time.December, 26, 9, 0, 0, 0, time.UTC)

func TestKeyCacheReusesKeysUntilTheyAreFiveMinutesOld(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())

	requireKey(t, cache, "key-1", iam.key("key-1"))
	clock.advance(maximumKeyLifetime - time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	iam.requireFetches(t, 1)

	clock.advance(time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	iam.requireFetches(t, 2)
}

func TestKeyCacheStopsTrustingARemovedKeyAfterIAMsShorterLifetime(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	iam.cacheControl = "max-age=60, public, must-revalidate"
	cache, clock := newTestKeyCache(t, iam.url())
	requireKey(t, cache, "key-1", iam.key("key-1"))

	iam.publish(t, "key-2")
	clock.advance(59 * time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	clock.advance(time.Second)
	requireKeyError(t, cache, "key-1", errUnknownKey)
}

func TestKeyCacheWaitsBetweenReloadsWhenTheLifetimeIsZero(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	iam.cacheControl = "max-age=0"
	cache, clock := newTestKeyCache(t, iam.url())

	requireKey(t, cache, "key-1", iam.key("key-1"))
	clock.advance(keyReloadInterval - time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	iam.requireFetches(t, 1)

	clock.advance(time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	iam.requireFetches(t, 2)
}

func TestKeyLifetimeFollowsCacheControlUpToTheMaximum(t *testing.T) {
	t.Parallel()
	tests := map[string]struct {
		values []string
		want   time.Duration
	}{
		"no header":            {want: maximumKeyLifetime},
		"no max-age":           {values: []string{"public"}, want: maximumKeyLifetime},
		"shorter":              {values: []string{"max-age=60, public, must-revalidate"}, want: time.Minute},
		"another order, case":  {values: []string{"public, Max-Age=60"}, want: time.Minute},
		"in a second header":   {values: []string{"public", "max-age=60"}, want: time.Minute},
		"zero":                 {values: []string{"max-age=0"}, want: 0},
		"above the maximum":    {values: []string{"max-age=3600"}, want: maximumKeyLifetime},
		"too large to parse":   {values: []string{"max-age=99999999999999999999"}, want: maximumKeyLifetime},
		"not a number":         {values: []string{"max-age=soon"}, want: maximumKeyLifetime},
		"negative":             {values: []string{"max-age=-1"}, want: maximumKeyLifetime},
		"shared cache max-age": {values: []string{"s-maxage=60"}, want: maximumKeyLifetime},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			if got := keyLifetime(http.Header{"Cache-Control": test.values}); got != test.want {
				t.Fatalf("keyLifetime() = %s, want %s", got, test.want)
			}
		})
	}
}

func TestKeyCacheLoadsANewlyRotatedKeyImmediately(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())
	requireKey(t, cache, "key-1", iam.key("key-1"))

	iam.publish(t, "key-1", "key-2")
	clock.advance(keyReloadInterval)

	requireKey(t, cache, "key-2", iam.key("key-2"))
	iam.requireFetches(t, 2)
}

func TestKeyCacheStopsTrustingARemovedKeyAfterReload(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())
	requireKey(t, cache, "key-1", iam.key("key-1"))

	iam.publish(t, "key-2")
	clock.advance(maximumKeyLifetime)

	requireKeyError(t, cache, "key-1", errUnknownKey)
}

func TestKeyCacheLimitsReloadsForUnknownKeyIDs(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())

	requireKeyError(t, cache, "made-up-1", errUnknownKey)
	requireKeyError(t, cache, "made-up-2", ErrKeysUnavailable)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	iam.requireFetches(t, 1)

	clock.advance(keyReloadInterval)
	requireKeyError(t, cache, "made-up-3", errUnknownKey)
	iam.requireFetches(t, 2)
}

func TestKeyCacheKeepsOldKeysForOneHourWhileIAMIsDown(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())
	requireKey(t, cache, "key-1", iam.key("key-1"))

	iam.fail(http.StatusServiceUnavailable)
	clock.advance(keyMaximumAge - time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
	requireKeyError(t, cache, "key-2", ErrKeysUnavailable)

	clock.advance(time.Second)
	requireKeyError(t, cache, "key-1", ErrKeysUnavailable)

	iam.publish(t, "key-1")
	clock.advance(12 * time.Second)
	requireKey(t, cache, "key-1", iam.key("key-1"))
}

func TestKeyCacheBacksOffFailedLoadsWithBoundedJitter(t *testing.T) {
	t.Parallel()
	for _, test := range []struct {
		name    string
		draw    func(time.Duration) time.Duration
		seconds []time.Duration
	}{
		{"minimum", func(time.Duration) time.Duration { return 0 }, []time.Duration{10, 16, 32, 48, 48}},
		{"maximum", func(n time.Duration) time.Duration { return n - 1 }, []time.Duration{12, 24, 48, 60, 60}},
	} {
		t.Run(test.name, func(t *testing.T) {
			t.Parallel()
			iam := newFakeIAM(t, "key-1")
			iam.fail(http.StatusInternalServerError)
			cache, clock := newTestKeyCache(t, iam.url())
			cache.randomDuration = test.draw

			requireKeyError(t, cache, "key-1", ErrKeysUnavailable)
			for i, seconds := range test.seconds {
				clock.advance(seconds*time.Second - time.Nanosecond)
				requireKeyError(t, cache, "other", ErrKeysUnavailable)
				iam.requireFetches(t, i+1)

				clock.advance(time.Nanosecond)
				requireKeyError(t, cache, "key-1", ErrKeysUnavailable)
				iam.requireFetches(t, i+2)
			}
		})
	}
}

func TestKeyCacheResetsBackoffEvenWhenReloadDoesNotFindRequestedKey(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, clock := newTestKeyCache(t, iam.url())
	cache.randomDuration = func(n time.Duration) time.Duration { return n - 1 }
	iam.fail(http.StatusServiceUnavailable)
	requireKeyError(t, cache, "missing", ErrKeysUnavailable)
	clock.advance(12 * time.Second)
	requireKeyError(t, cache, "missing", ErrKeysUnavailable)

	clock.advance(24 * time.Second)
	iam.publish(t, "key-1")
	requireKeyError(t, cache, "missing", errUnknownKey)
	requireKey(t, cache, "key-1", iam.key("key-1"))

	iam.fail(http.StatusServiceUnavailable)
	clock.advance(keyReloadInterval)
	requireKeyError(t, cache, "key-2", ErrKeysUnavailable)
	iam.requireFetches(t, 4)
	iam.publish(t, "key-2")
	clock.advance(12 * time.Second)
	requireKey(t, cache, "key-2", iam.key("key-2"))
}

func TestKeyCacheSharesOneFetchBetweenConcurrentRequests(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, _ := newTestKeyCache(t, iam.url())

	var group sync.WaitGroup
	for range 20 {
		group.Go(func() {
			if _, err := cache.Key(context.Background(), "key-1"); err != nil {
				t.Errorf("Key() error = %v", err)
			}
		})
	}
	group.Wait()

	iam.requireFetches(t, 1)
}

func TestKeyCacheFinishesLoadingWhenTheCallerDisconnects(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	cache, _ := newTestKeyCache(t, iam.url())
	ctx, cancel := context.WithCancel(context.Background())
	cancel()

	if _, err := cache.Key(ctx, "key-1"); err != nil {
		t.Fatalf("Key() error = %v", err)
	}
}

func TestKeyCacheDoesNotFollowRedirects(t *testing.T) {
	t.Parallel()
	iam := newFakeIAM(t, "key-1")
	redirect := httptest.NewServer(http.RedirectHandler(iam.url(), http.StatusFound))
	t.Cleanup(redirect.Close)
	cache, _ := newTestKeyCache(t, redirect.URL)

	requireKeyError(t, cache, "key-1", ErrKeysUnavailable)
	iam.requireFetches(t, 0)
}

func TestKeyCacheRejectsAnOversizedResponse(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(writer, strings.Repeat(" ", maximumKeySetBytes+1))
	}))
	t.Cleanup(server.Close)
	cache, _ := newTestKeyCache(t, server.URL)

	requireKeyError(t, cache, "key-1", ErrKeysUnavailable)
}

func TestParseKeySetSkipsUnusableKeys(t *testing.T) {
	t.Parallel()
	usable := newJSONWebKey("usable", &newSigningKey(t).PublicKey)
	change := func(edit func(*jsonWebKey)) jsonWebKey {
		key := usable
		key.ID = "unusable"
		edit(&key)
		return key
	}
	short := new(big.Int).Lsh(big.NewInt(1), minimumRSABits-2)

	tests := map[string]jsonWebKey{
		"another key type":   change(func(key *jsonWebKey) { key.Type = "EC" }),
		"encryption key":     change(func(key *jsonWebKey) { key.Use = "enc" }),
		"another algorithm":  change(func(key *jsonWebKey) { key.Algorithm = "HS256" }),
		"missing ID":         change(func(key *jsonWebKey) { key.ID = "" }),
		"malformed modulus":  change(func(key *jsonWebKey) { key.Modulus = "!" }),
		"malformed exponent": change(func(key *jsonWebKey) { key.Exponent = "!" }),
		"even exponent":      change(func(key *jsonWebKey) { key.Exponent = "Ag" }),
		"exponent of one":    change(func(key *jsonWebKey) { key.Exponent = "AQ" }),
		"huge exponent":      change(func(key *jsonWebKey) { key.Exponent = "_____w" }),
		"short modulus": change(func(key *jsonWebKey) {
			key.Modulus = base64.RawURLEncoding.EncodeToString(short.Bytes())
		}),
	}
	for name, unusable := range tests {
		t.Run(name, func(t *testing.T) {
			t.Parallel()

			keys, err := parseKeySet(encodeKeySet(t, unusable, usable))
			if err != nil {
				t.Fatalf("parseKeySet() error = %v", err)
			}
			if len(keys) != 1 || keys["usable"] == nil {
				t.Fatalf("keys = %v, want only the usable key", keys)
			}

			if _, err := parseKeySet(encodeKeySet(t, unusable)); err == nil {
				t.Fatal("parseKeySet() accepted a set without a usable key")
			}
		})
	}
}

func TestParseKeySetRejectsMalformedJSON(t *testing.T) {
	t.Parallel()
	if _, err := parseKeySet([]byte("<html>")); err == nil {
		t.Fatal("parseKeySet() error = nil")
	}
}

// fakeIAM serves a key set and counts how often it is fetched.
type fakeIAM struct {
	server       *httptest.Server
	mutex        sync.Mutex
	pairs        map[string]*rsa.PrivateKey
	payload      []byte
	status       int
	cacheControl string
	fetches      int
}

func newFakeIAM(t *testing.T, keyIDs ...string) *fakeIAM {
	t.Helper()
	iam := &fakeIAM{pairs: map[string]*rsa.PrivateKey{}}
	iam.publish(t, keyIDs...)
	iam.server = httptest.NewServer(iam)
	t.Cleanup(iam.server.Close)
	return iam
}

func (iam *fakeIAM) ServeHTTP(writer http.ResponseWriter, _ *http.Request) {
	iam.mutex.Lock()
	defer iam.mutex.Unlock()
	iam.fetches++
	if iam.cacheControl != "" {
		writer.Header().Set("Cache-Control", iam.cacheControl)
	}
	writer.WriteHeader(iam.status)
	_, _ = writer.Write(iam.payload)
}

func (iam *fakeIAM) publish(t *testing.T, keyIDs ...string) {
	t.Helper()
	iam.mutex.Lock()
	defer iam.mutex.Unlock()
	published := make([]jsonWebKey, 0, len(keyIDs))
	for _, id := range keyIDs {
		if iam.pairs[id] == nil {
			iam.pairs[id] = newSigningKey(t)
		}
		published = append(published, newJSONWebKey(id, &iam.pairs[id].PublicKey))
	}
	iam.payload = encodeKeySet(t, published...)
	iam.status = http.StatusOK
}

func (iam *fakeIAM) fail(status int) {
	iam.mutex.Lock()
	defer iam.mutex.Unlock()
	iam.status = status
}

func (iam *fakeIAM) url() string { return iam.server.URL }

func (iam *fakeIAM) key(id string) *rsa.PublicKey { return &iam.pairs[id].PublicKey }

func (iam *fakeIAM) requireFetches(t *testing.T, want int) {
	t.Helper()
	iam.mutex.Lock()
	defer iam.mutex.Unlock()
	if iam.fetches != want {
		t.Fatalf("key set fetches = %d, want %d", iam.fetches, want)
	}
}

type testClock struct{ now time.Time }

func (clock *testClock) advance(duration time.Duration) { clock.now = clock.now.Add(duration) }

func newTestKeyCache(t *testing.T, url string) (*KeyCache, *testClock) {
	t.Helper()
	cache, err := NewKeyCache(url, slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatalf("NewKeyCache() error = %v", err)
	}
	clock := &testClock{now: testNow}
	cache.now = func() time.Time { return clock.now }
	return cache, clock
}

func requireKey(t *testing.T, cache *KeyCache, id string, want *rsa.PublicKey) {
	t.Helper()
	key, err := cache.Key(context.Background(), id)
	if err != nil {
		t.Fatalf("Key(%q) error = %v", id, err)
	}
	if !key.Equal(want) {
		t.Fatalf("Key(%q) returned another key", id)
	}
}

func requireKeyError(t *testing.T, cache *KeyCache, id string, want error) {
	t.Helper()
	if _, err := cache.Key(context.Background(), id); !errors.Is(err, want) {
		t.Fatalf("Key(%q) error = %v, want %v", id, err, want)
	}
}

func newSigningKey(t *testing.T) *rsa.PrivateKey {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, minimumRSABits)
	if err != nil {
		t.Fatalf("generate signing key: %v", err)
	}
	return key
}

func newJSONWebKey(id string, key *rsa.PublicKey) jsonWebKey {
	return jsonWebKey{
		Type: "RSA", Use: "sig", ID: id, Algorithm: signingAlgorithm,
		Modulus:  base64.RawURLEncoding.EncodeToString(key.N.Bytes()),
		Exponent: base64.RawURLEncoding.EncodeToString(big.NewInt(int64(key.E)).Bytes()),
	}
}

func encodeKeySet(t *testing.T, keys ...jsonWebKey) []byte {
	t.Helper()
	payload, err := json.Marshal(map[string][]jsonWebKey{"keys": keys})
	if err != nil {
		t.Fatalf("encode key set: %v", err)
	}
	return payload
}
