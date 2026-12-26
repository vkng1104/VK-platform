package auth

import (
	"context"
	"crypto/rsa"
	"errors"
	"fmt"
	"time"

	"github.com/golang-jwt/jwt/v5"
	"github.com/google/uuid"
)

const (
	clockAllowance       = 30 * time.Second
	maximumTokenLifetime = 15 * time.Minute
	maximumTokenBytes    = 8 << 10
)

var ErrInvalidToken = errors.New("access token is invalid")

// User is the signed-in caller, as stated by a verified IAM access token.
type User struct {
	AccountID             uuid.UUID
	SessionID             uuid.UUID
	AuthenticationMethods []string
}

// PublicKeys finds the key that signed a token. It returns ErrKeysUnavailable when it cannot
// tell whether the key is valid.
type PublicKeys interface {
	Key(ctx context.Context, id string) (*rsa.PublicKey, error)
}

type VerifierSettings struct {
	Issuer   string
	Audience string
}

// Verifier checks IAM access tokens locally, without calling IAM for each request.
type Verifier struct {
	keys   PublicKeys
	parser *jwt.Parser
}

func NewVerifier(keys PublicKeys, settings VerifierSettings) (*Verifier, error) {
	return newVerifier(keys, settings, time.Now)
}

func newVerifier(keys PublicKeys, settings VerifierSettings, now func() time.Time) (*Verifier, error) {
	if keys == nil {
		return nil, errors.New("IAM public keys are required")
	}
	if settings.Issuer == "" || settings.Audience == "" {
		return nil, errors.New("access token issuer and audience are required")
	}

	return &Verifier{
		keys: keys,
		parser: jwt.NewParser(
			jwt.WithValidMethods([]string{signingAlgorithm}),
			jwt.WithIssuer(settings.Issuer),
			// IAM gives service tokens another audience, so this also rejects those.
			jwt.WithAudience(settings.Audience),
			jwt.WithExpirationRequired(),
			jwt.WithIssuedAt(),
			jwt.WithLeeway(clockAllowance),
			jwt.WithTimeFunc(now),
		),
	}, nil
}

type accessTokenClaims struct {
	jwt.RegisteredClaims
	SessionID             string   `json:"sid"`
	AuthenticationMethods []string `json:"amr"`
}

// Verify returns the token's user. The error is ErrInvalidToken, or ErrKeysUnavailable when
// the token cannot be judged right now.
func (verifier *Verifier) Verify(ctx context.Context, token string) (User, error) {
	if len(token) > maximumTokenBytes {
		return User{}, fmt.Errorf("%w: token is too large", ErrInvalidToken)
	}

	var claims accessTokenClaims
	_, err := verifier.parser.ParseWithClaims(token, &claims, func(parsed *jwt.Token) (any, error) {
		keyID, _ := parsed.Header["kid"].(string)
		if keyID == "" {
			return nil, errors.New("key ID is missing")
		}
		return verifier.keys.Key(ctx, keyID)
	})
	if errors.Is(err, ErrKeysUnavailable) {
		return User{}, ErrKeysUnavailable
	}
	if err != nil {
		return User{}, fmt.Errorf("%w: %w", ErrInvalidToken, err)
	}

	return claims.user()
}

func (claims accessTokenClaims) user() (User, error) {
	if claims.IssuedAt == nil {
		return User{}, fmt.Errorf("%w: issue time is missing", ErrInvalidToken)
	}
	if claims.ExpiresAt.Sub(claims.IssuedAt.Time) > maximumTokenLifetime {
		return User{}, fmt.Errorf("%w: lifetime is too long", ErrInvalidToken)
	}

	accountID, err := uuid.Parse(claims.Subject)
	if err != nil {
		return User{}, fmt.Errorf("%w: subject is not an account ID", ErrInvalidToken)
	}
	sessionID, err := uuid.Parse(claims.SessionID)
	if err != nil {
		return User{}, fmt.Errorf("%w: session ID is invalid", ErrInvalidToken)
	}

	return User{
		AccountID:             accountID,
		SessionID:             sessionID,
		AuthenticationMethods: claims.AuthenticationMethods,
	}, nil
}
