package auth

import (
	"context"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math/big"
	"math/rand/v2"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	// maximumKeyLifetime caps the cache lifetime IAM advertises, and applies when IAM sends
	// none. A key IAM removed as compromised stops being trusted here within that lifetime
	// while IAM is reachable.
	maximumKeyLifetime = 5 * time.Minute
	// keyMaximumAge bounds how long old keys are trusted when IAM cannot be reached. IAM asks
	// for must-revalidate; we go past it on purpose, so an IAM outage does not sign users out.
	keyMaximumAge = time.Hour
	// keyReloadInterval stops made-up key IDs, or a very short advertised lifetime, from
	// flooding IAM with requests.
	keyReloadInterval    = 10 * time.Second
	maximumReloadBackoff = time.Minute
	keyFetchTimeout      = 2 * time.Second

	maximumKeySetBytes = 64 << 10
	minimumRSABits     = 2048
	signingAlgorithm   = "RS256"
)

var (
	// ErrKeysUnavailable means the token cannot be judged right now, not that it is invalid.
	ErrKeysUnavailable = errors.New("IAM signing keys are unavailable")
	errUnknownKey      = errors.New("token was signed with an unknown key")
)

// KeyCache holds IAM's public signing keys. It loads them on first use, so the API can start
// and serve public routes while IAM is down.
type KeyCache struct {
	url            string
	client         *http.Client
	logger         *slog.Logger
	now            func() time.Time
	randomDuration func(time.Duration) time.Duration

	// The mutex is held during a fetch, so concurrent requests share one call to IAM.
	mutex        sync.Mutex
	keys         map[string]*rsa.PublicKey
	loadedAt     time.Time
	lifetime     time.Duration
	nextReloadAt time.Time
	backoff      time.Duration
}

func NewKeyCache(url string, logger *slog.Logger) (*KeyCache, error) {
	if url == "" {
		return nil, errors.New("IAM key set URL is required")
	}
	if logger == nil {
		logger = slog.Default()
	}

	return &KeyCache{
		url: url,
		client: &http.Client{
			Timeout: keyFetchTimeout,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
		logger:         logger,
		now:            time.Now,
		randomDuration: rand.N[time.Duration],
	}, nil
}

// Key returns the public key with the given ID, reloading the key set when it is old or does
// not contain the ID. A newly rotated key signs immediately, so an unknown ID can be valid.
func (cache *KeyCache) Key(ctx context.Context, id string) (*rsa.PublicKey, error) {
	cache.mutex.Lock()
	defer cache.mutex.Unlock()

	now := cache.now()
	if key, found := cache.keys[id]; found && now.Sub(cache.loadedAt) < cache.lifetime {
		return key, nil
	}

	reloaded := false
	if !now.Before(cache.nextReloadAt) {
		reloaded = cache.reload(ctx, now)
	}

	if now.Sub(cache.loadedAt) >= keyMaximumAge {
		return nil, ErrKeysUnavailable
	}
	if key, found := cache.keys[id]; found {
		return key, nil
	}
	if reloaded {
		return nil, errUnknownKey
	}

	return nil, ErrKeysUnavailable
}

func (cache *KeyCache) reload(ctx context.Context, now time.Time) bool {
	keys, lifetime, err := cache.fetch(ctx)
	if err != nil {
		// Double the base delay, not the randomized delay. Sample once per failure
		// so waiting requests cannot move the deadline.
		cache.backoff = min(maximumReloadBackoff, max(keyReloadInterval, 2*cache.backoff))
		delay := cache.jitteredReloadDelay()
		cache.nextReloadAt = now.Add(delay)
		cache.logger.WarnContext(ctx, "load IAM signing keys failed", "error", err, "reload_interval", delay)
		return false
	}

	cache.backoff = 0
	cache.nextReloadAt = now.Add(keyReloadInterval)
	cache.keys = keys
	cache.loadedAt = now
	cache.lifetime = lifetime
	return true
}

// Sample uniformly within the allowed part of the ±20% window. This keeps
// replicas spread out even at the minimum and maximum delays.
func (cache *KeyCache) jitteredReloadDelay() time.Duration {
	base := cache.backoff
	spread := base / 5
	low := max(keyReloadInterval, base-spread)
	high := min(maximumReloadBackoff, base+spread)
	return low + cache.randomDuration(high-low+1)
}

func (cache *KeyCache) fetch(ctx context.Context) (map[string]*rsa.PublicKey, time.Duration, error) {
	// Other requests wait for this result, so one caller disconnecting must not cancel it.
	request, err := http.NewRequestWithContext(context.WithoutCancel(ctx), http.MethodGet, cache.url, nil)
	if err != nil {
		return nil, 0, fmt.Errorf("create key set request: %w", err)
	}
	request.Header.Set("Accept", "application/json")

	response, err := cache.client.Do(request)
	if err != nil {
		return nil, 0, fmt.Errorf("request key set: %w", err)
	}
	defer func() { _ = response.Body.Close() }()

	if response.StatusCode != http.StatusOK {
		return nil, 0, fmt.Errorf("request key set: unexpected status %d", response.StatusCode)
	}

	payload, err := io.ReadAll(io.LimitReader(response.Body, maximumKeySetBytes+1))
	if err != nil {
		return nil, 0, fmt.Errorf("read key set: %w", err)
	}
	if len(payload) > maximumKeySetBytes {
		return nil, 0, errors.New("read key set: response is too large")
	}

	keys, err := parseKeySet(payload)
	if err != nil {
		return nil, 0, err
	}

	return keys, keyLifetime(response.Header), nil
}

// keyLifetime reads max-age from Cache-Control, up to maximumKeyLifetime.
func keyLifetime(header http.Header) time.Duration {
	for directive := range strings.SplitSeq(strings.Join(header.Values("Cache-Control"), ","), ",") {
		name, value, _ := strings.Cut(strings.TrimSpace(directive), "=")
		if !strings.EqualFold(name, "max-age") {
			continue
		}
		seconds, err := strconv.ParseUint(value, 10, 31)
		if err != nil {
			return maximumKeyLifetime
		}
		return min(time.Duration(seconds)*time.Second, maximumKeyLifetime)
	}

	return maximumKeyLifetime
}

type jsonWebKey struct {
	Type      string `json:"kty"`
	Use       string `json:"use"`
	ID        string `json:"kid"`
	Algorithm string `json:"alg"`
	Modulus   string `json:"n"`
	Exponent  string `json:"e"`
}

func parseKeySet(payload []byte) (map[string]*rsa.PublicKey, error) {
	var keySet struct {
		Keys []jsonWebKey `json:"keys"`
	}
	if err := json.Unmarshal(payload, &keySet); err != nil {
		return nil, fmt.Errorf("decode key set: %w", err)
	}

	keys := make(map[string]*rsa.PublicKey, len(keySet.Keys))
	for _, candidate := range keySet.Keys {
		if key, usable := candidate.publicKey(); usable {
			keys[candidate.ID] = key
		}
	}
	if len(keys) == 0 {
		return nil, errors.New("key set has no usable RS256 signing key")
	}

	return keys, nil
}

func (key jsonWebKey) publicKey() (*rsa.PublicKey, bool) {
	if key.Type != "RSA" || key.Use != "sig" || key.Algorithm != signingAlgorithm || key.ID == "" {
		return nil, false
	}

	modulusBytes, err := base64.RawURLEncoding.DecodeString(key.Modulus)
	if err != nil {
		return nil, false
	}
	exponentBytes, err := base64.RawURLEncoding.DecodeString(key.Exponent)
	if err != nil {
		return nil, false
	}

	modulus := new(big.Int).SetBytes(modulusBytes)
	exponent := new(big.Int).SetBytes(exponentBytes)
	if modulus.BitLen() < minimumRSABits ||
		exponent.BitLen() < 2 || exponent.BitLen() > 31 || exponent.Bit(0) == 0 {
		return nil, false
	}

	return &rsa.PublicKey{N: modulus, E: int(exponent.Int64())}, true
}
