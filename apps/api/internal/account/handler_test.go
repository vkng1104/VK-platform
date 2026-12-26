package account_test

import (
	"context"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/google/uuid"
	"github.com/vkng1104/VK-platform/apps/api/internal/account"
	"github.com/vkng1104/VK-platform/apps/api/internal/platform/auth"
	"github.com/vkng1104/VK-platform/apps/api/internal/platform/httpserver"
)

func TestCurrentAccountReturnsTheTokenUser(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name        string
		methods     []auth.AuthenticationMethod
		wantMethods string
	}{
		{name: "with methods", methods: []auth.AuthenticationMethod{auth.AuthenticationMethodEmailOTP}, wantMethods: `["email_otp"]`},
		{name: "without methods", methods: nil, wantMethods: `[]`},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			t.Parallel()
			response := getMe(t, stubVerifier{user: auth.User{
				AccountID:             uuid.MustParse("8c359d35-f8d7-4e2f-a3f5-a14242fe621f"),
				SessionID:             uuid.MustParse("5b0f0c52-3c0e-4c55-9d0c-0d5c1c6f0a11"),
				AuthenticationMethods: test.methods,
			}})

			want := `{"account":{"id":"8c359d35-f8d7-4e2f-a3f5-a14242fe621f",` +
				`"session_id":"5b0f0c52-3c0e-4c55-9d0c-0d5c1c6f0a11",` +
				`"authentication_methods":` + test.wantMethods + "}}\n"
			if response.Code != http.StatusOK || response.Body.String() != want {
				t.Fatalf("status = %d, body = %s, want %s", response.Code, response.Body.String(), want)
			}
		})
	}
}

func TestCurrentAccountIsProtected(t *testing.T) {
	t.Parallel()
	response := getMe(t, stubVerifier{err: auth.ErrInvalidToken})
	if response.Code != http.StatusUnauthorized {
		t.Fatalf("status = %d, want 401", response.Code)
	}
}

type stubVerifier struct {
	user auth.User
	err  error
}

func (verifier stubVerifier) Verify(context.Context, string) (auth.User, error) {
	return verifier.user, verifier.err
}

func getMe(t *testing.T, verifier auth.TokenVerifier) *httptest.ResponseRecorder {
	t.Helper()
	logger := slog.New(slog.DiscardHandler)
	middleware, err := auth.NewMiddleware(verifier, logger)
	if err != nil {
		t.Fatalf("NewMiddleware() error = %v", err)
	}
	handler, err := account.NewHandler(middleware, logger)
	if err != nil {
		t.Fatalf("NewHandler() error = %v", err)
	}

	request := httptest.NewRequest(http.MethodGet, "/api/v1/me", nil)
	request.Header.Set("Authorization", "Bearer token")
	response := httptest.NewRecorder()
	httpserver.NewHandler(handler).ServeHTTP(response, request)
	return response
}
