package auth

import (
	"context"
	"crypto/rsa"
	"errors"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"
)

const (
	testIssuer    = "https://iam.example.test"
	testAudience  = "vk-platform-api"
	testAccountID = "8c359d35-f8d7-4e2f-a3f5-a14242fe621f"
	testSessionID = "5b0f0c52-3c0e-4c55-9d0c-0d5c1c6f0a11"
)

func TestVerifierReturnsTheTokenUser(t *testing.T) {
	t.Parallel()
	signingKey := newSigningKey(t)
	verifier := newTestVerifier(t, staticKeys{key: &signingKey.PublicKey})

	user, err := verifier.Verify(context.Background(), signToken(t, signingKey, validClaims()))
	if err != nil {
		t.Fatalf("Verify() error = %v", err)
	}
	if user.AccountID.String() != testAccountID || user.SessionID.String() != testSessionID ||
		!reflect.DeepEqual(user.AuthenticationMethods, []AuthenticationMethod{AuthenticationMethodEmailOTP}) {
		t.Fatalf("user = %#v", user)
	}
}

func TestVerifierChecksEveryClaim(t *testing.T) {
	t.Parallel()
	signingKey := newSigningKey(t)
	verifier := newTestVerifier(t, staticKeys{key: &signingKey.PublicKey})
	at := func(offset time.Duration) int64 { return testNow.Add(offset).Unix() }

	tests := []struct {
		name      string
		changes   jwt.MapClaims // A nil value removes the claim.
		wantValid bool
	}{
		{name: "one of several audiences", changes: jwt.MapClaims{"aud": []string{"other", testAudience}}, wantValid: true},
		{name: "an unknown authentication method", changes: jwt.MapClaims{"amr": []string{"passkey"}}, wantValid: true},
		{name: "just expired, inside clock allowance", changes: jwt.MapClaims{"exp": at(-29 * time.Second)}, wantValid: true},
		{name: "issued slightly ahead, inside clock allowance", changes: jwt.MapClaims{"iat": at(29 * time.Second), "nbf": at(29 * time.Second)}, wantValid: true},
		{name: "new token with a long lifetime", changes: jwt.MapClaims{"iat": at(0), "exp": at(30 * time.Minute)}, wantValid: true},
		{name: "oldest accepted age", changes: jwt.MapClaims{"iat": at(-maximumTokenAge - clockAllowance), "exp": at(15 * time.Minute)}, wantValid: true},
		{name: "expired", changes: jwt.MapClaims{"exp": at(-31 * time.Second)}},
		{name: "no expiry", changes: jwt.MapClaims{"exp": nil}},
		{name: "issued in the future", changes: jwt.MapClaims{"iat": at(31 * time.Second)}},
		{name: "no issue time", changes: jwt.MapClaims{"iat": nil}},
		{name: "not valid yet", changes: jwt.MapClaims{"nbf": at(31 * time.Second)}},
		{name: "unexpired but too old", changes: jwt.MapClaims{"iat": at(-maximumTokenAge - clockAllowance - time.Second), "exp": at(15 * time.Minute)}},
		{name: "another issuer", changes: jwt.MapClaims{"iss": "https://other.example.test"}},
		{name: "no issuer", changes: jwt.MapClaims{"iss": nil}},
		{name: "service token audience", changes: jwt.MapClaims{"aud": "vk-platform-services"}},
		{name: "no audience", changes: jwt.MapClaims{"aud": nil}},
		{name: "subject is not an account ID", changes: jwt.MapClaims{"sub": "vk-platform-service"}},
		{name: "no session ID", changes: jwt.MapClaims{"sid": nil}},
		{name: "malformed session ID", changes: jwt.MapClaims{"sid": "session"}},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			t.Parallel()
			claims := validClaims()
			for name, value := range test.changes {
				if value == nil {
					delete(claims, name)
				} else {
					claims[name] = value
				}
			}

			_, err := verifier.Verify(context.Background(), signToken(t, signingKey, claims))
			if test.wantValid && err != nil {
				t.Fatalf("Verify() error = %v", err)
			}
			if !test.wantValid && !errors.Is(err, ErrInvalidToken) {
				t.Fatalf("Verify() error = %v, want ErrInvalidToken", err)
			}
		})
	}
}

func TestVerifierRejectsUntrustedSignatures(t *testing.T) {
	t.Parallel()
	signingKey := newSigningKey(t)
	verifier := newTestVerifier(t, staticKeys{key: &signingKey.PublicKey})
	sign := func(method jwt.SigningMethod, keyID any, key any) string {
		token := jwt.NewWithClaims(method, validClaims())
		if keyID != nil {
			token.Header["kid"] = keyID
		}
		signed, err := token.SignedString(key)
		if err != nil {
			t.Fatalf("sign token: %v", err)
		}
		return signed
	}
	parts := strings.Split(signToken(t, signingKey, validClaims()), ".")
	otherParts := strings.Split(signToken(t, newSigningKey(t), validClaims()), ".")

	tests := map[string]string{
		"signed by another key":    strings.Join(otherParts, "."),
		"signature from elsewhere": parts[0] + "." + parts[1] + "." + otherParts[2],
		"no signature":             sign(jwt.SigningMethodNone, "key-1", jwt.UnsafeAllowNoneSignatureType),
		"HMAC with a shared key":   sign(jwt.SigningMethodHS256, "key-1", signingKey.N.Bytes()),
		"another RSA algorithm":    sign(jwt.SigningMethodRS512, "key-1", signingKey),
		"no key ID":                sign(jwt.SigningMethodRS256, nil, signingKey),
		"key ID is not text":       sign(jwt.SigningMethodRS256, 1, signingKey),
		"not a JWT":                "opaque-token",
		"too large":                strings.Repeat("a", maximumTokenBytes+1),
	}
	for name, token := range tests {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			if _, err := verifier.Verify(context.Background(), token); !errors.Is(err, ErrInvalidToken) {
				t.Fatalf("Verify() error = %v, want ErrInvalidToken", err)
			}
		})
	}
}

func TestVerifierSeparatesUnknownKeysFromUnavailableKeys(t *testing.T) {
	t.Parallel()
	token := signToken(t, newSigningKey(t), validClaims())

	_, err := newTestVerifier(t, staticKeys{err: errUnknownKey}).Verify(context.Background(), token)
	if !errors.Is(err, ErrInvalidToken) {
		t.Fatalf("unknown key error = %v, want ErrInvalidToken", err)
	}

	_, err = newTestVerifier(t, staticKeys{err: ErrKeysUnavailable}).Verify(context.Background(), token)
	if !errors.Is(err, ErrKeysUnavailable) || errors.Is(err, ErrInvalidToken) {
		t.Fatalf("unavailable keys error = %v, want only ErrKeysUnavailable", err)
	}
}

type staticKeys struct {
	key *rsa.PublicKey
	err error
}

func (keys staticKeys) Key(context.Context, string) (*rsa.PublicKey, error) {
	return keys.key, keys.err
}

func newTestVerifier(t *testing.T, keys PublicKeys) *Verifier {
	t.Helper()
	verifier, err := newVerifier(keys, VerifierSettings{Issuer: testIssuer, Audience: testAudience},
		func() time.Time { return testNow })
	if err != nil {
		t.Fatalf("newVerifier() error = %v", err)
	}
	return verifier
}

func validClaims() jwt.MapClaims {
	return jwt.MapClaims{
		"iss": testIssuer, "aud": testAudience, "sub": testAccountID, "sid": testSessionID,
		"client_id": "vk-platform-bff", "amr": []string{"email_otp"},
		"iat": testNow.Add(-time.Minute).Unix(),
		"nbf": testNow.Add(-time.Minute).Unix(),
		"exp": testNow.Add(4 * time.Minute).Unix(),
	}
}

func signToken(t *testing.T, key *rsa.PrivateKey, claims jwt.MapClaims) string {
	t.Helper()
	token := jwt.NewWithClaims(jwt.SigningMethodRS256, claims)
	token.Header["kid"] = "key-1"
	signed, err := token.SignedString(key)
	if err != nil {
		t.Fatalf("sign token: %v", err)
	}
	return signed
}
