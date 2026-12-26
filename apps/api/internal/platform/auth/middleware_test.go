package auth_test

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/google/uuid"
	"github.com/vkng1104/VK-platform/apps/api/internal/platform/auth"
	"github.com/vkng1104/VK-platform/apps/api/internal/platform/httpx"
)

const secretToken = "header.payload.signature"

func TestRequireUserPassesTheVerifiedUserOn(t *testing.T) {
	t.Parallel()
	want := auth.User{AccountID: uuid.New(), SessionID: uuid.New()}
	verifier := &fakeVerifier{user: want}
	var got auth.User
	handler := protect(t, verifier, nil, func(_ http.ResponseWriter, request *http.Request) {
		got, _ = auth.UserFromContext(request.Context())
	})

	response := serve(handler, "bearer "+secretToken)

	if response.Code != http.StatusOK || got.AccountID != want.AccountID || got.SessionID != want.SessionID {
		t.Fatalf("status = %d, user = %#v", response.Code, got)
	}
	if verifier.token != secretToken {
		t.Fatalf("verified token = %q", verifier.token)
	}
	if response.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("Cache-Control = %q", response.Header().Get("Cache-Control"))
	}
}

func TestRequireUserAsksForATokenWhenNoneIsUsable(t *testing.T) {
	t.Parallel()
	tests := map[string][]string{
		"no header":      nil,
		"another scheme": {"Basic dXNlcjpwYXNz"},
		"scheme only":    {"Bearer"},
		"empty token":    {"Bearer  "},
		"two headers":    {"Bearer one", "Bearer two"},
	}
	for name, headers := range tests {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			verifier := &fakeVerifier{}
			response := serve(protect(t, verifier, nil, failIfCalled(t)), headers...)

			requirePublicError(t, response, http.StatusUnauthorized, "AUTHENTICATION_REQUIRED", false)
			if response.Header().Get("WWW-Authenticate") != "Bearer" {
				t.Fatalf("WWW-Authenticate = %q", response.Header().Get("WWW-Authenticate"))
			}
			if verifier.called {
				t.Fatal("verifier ran without a token")
			}
		})
	}
}

func TestRequireUserMapsVerificationFailures(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name          string
		err           error
		status        int
		code          string
		retryable     bool
		wantChallenge string
	}{
		{
			name: "invalid token", err: fmt.Errorf("%w: expired", auth.ErrInvalidToken),
			status: http.StatusUnauthorized, code: "INVALID_ACCESS_TOKEN",
			wantChallenge: `Bearer error="invalid_token"`,
		},
		{
			name: "keys unavailable", err: auth.ErrKeysUnavailable,
			status: http.StatusServiceUnavailable, code: "AUTHENTICATION_UNAVAILABLE", retryable: true,
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			t.Parallel()
			var logs bytes.Buffer
			logger := slog.New(slog.NewTextHandler(&logs, nil))
			response := serve(protect(t, &fakeVerifier{err: test.err}, logger, failIfCalled(t)), "Bearer "+secretToken)

			requirePublicError(t, response, test.status, test.code, test.retryable)
			if got := response.Header().Get("WWW-Authenticate"); got != test.wantChallenge {
				t.Fatalf("WWW-Authenticate = %q, want %q", got, test.wantChallenge)
			}
			if !strings.Contains(logs.String(), response.Header().Get(httpx.RequestIDHeader)) {
				t.Fatalf("log has no request ID: %s", logs.String())
			}
			if strings.Contains(logs.String(), secretToken) {
				t.Fatal("log contains the access token")
			}
		})
	}
}

type fakeVerifier struct {
	user   auth.User
	err    error
	token  string
	called bool
}

func (verifier *fakeVerifier) Verify(_ context.Context, token string) (auth.User, error) {
	verifier.called = true
	verifier.token = token
	return verifier.user, verifier.err
}

func protect(t *testing.T, verifier auth.TokenVerifier, logger *slog.Logger, next http.HandlerFunc) http.Handler {
	t.Helper()
	if logger == nil {
		logger = slog.New(slog.DiscardHandler)
	}
	middleware, err := auth.NewMiddleware(verifier, logger)
	if err != nil {
		t.Fatalf("NewMiddleware() error = %v", err)
	}
	return httpx.WithRequestID(middleware.RequireUser(next))
}

func failIfCalled(t *testing.T) http.HandlerFunc {
	return func(http.ResponseWriter, *http.Request) { t.Error("protected handler ran") }
}

func serve(handler http.Handler, authorization ...string) *httptest.ResponseRecorder {
	request := httptest.NewRequest(http.MethodGet, "/protected", nil)
	for _, value := range authorization {
		request.Header.Add("Authorization", value)
	}
	response := httptest.NewRecorder()
	handler.ServeHTTP(response, request)
	return response
}

func requirePublicError(t *testing.T, response *httptest.ResponseRecorder, status int, code string, retryable bool) {
	t.Helper()
	var body httpx.ErrorResponse
	if err := json.Unmarshal(response.Body.Bytes(), &body); err != nil {
		t.Fatalf("decode error response: %v", err)
	}
	if response.Code != status || body.Code != code || body.Retryable != retryable || body.RequestID == "" {
		t.Fatalf("status = %d, body = %#v", response.Code, body)
	}
	if response.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("Cache-Control = %q", response.Header().Get("Cache-Control"))
	}
}
