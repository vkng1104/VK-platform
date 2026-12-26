package auth

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"strings"

	"github.com/vkng1104/VK-platform/apps/api/internal/platform/httpx"
)

const (
	authenticationRequiredCode    = "AUTHENTICATION_REQUIRED"
	invalidAccessTokenCode        = "INVALID_ACCESS_TOKEN"
	authenticationUnavailableCode = "AUTHENTICATION_UNAVAILABLE"
)

type TokenVerifier interface {
	Verify(ctx context.Context, token string) (User, error)
}

type userContextKey struct{}

// UserFromContext returns the user that RequireUser stored for this request.
func UserFromContext(ctx context.Context) (User, bool) {
	user, found := ctx.Value(userContextKey{}).(User)
	return user, found
}

// Middleware protects routes that need a signed-in user.
type Middleware struct {
	verifier TokenVerifier
	logger   *slog.Logger
}

func NewMiddleware(verifier TokenVerifier, logger *slog.Logger) (*Middleware, error) {
	if verifier == nil {
		return nil, errors.New("access token verifier is required")
	}
	if logger == nil {
		logger = slog.Default()
	}

	return &Middleware{verifier: verifier, logger: logger}, nil
}

// RequireUser runs next only for a request with a valid access token. Responses are private to
// one user, so none of them may be cached.
func (middleware *Middleware) RequireUser(next http.Handler) http.Handler {
	return http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		writer.Header().Set("Cache-Control", "no-store")

		token, found := bearerToken(request)
		if !found {
			writer.Header().Set("WWW-Authenticate", "Bearer")
			middleware.writeError(writer, request, http.StatusUnauthorized, httpx.PublicError{
				Code: authenticationRequiredCode, Message: "Sign in to use this resource.", Retryable: false,
			})
			return
		}

		user, err := middleware.verifier.Verify(request.Context(), token)
		if errors.Is(err, ErrInvalidToken) {
			middleware.logger.InfoContext(request.Context(), "access token rejected",
				"error", err, "request_id", httpx.RequestID(request.Context()))
			writer.Header().Set("WWW-Authenticate", `Bearer error="invalid_token"`)
			middleware.writeError(writer, request, http.StatusUnauthorized, httpx.PublicError{
				Code: invalidAccessTokenCode, Message: "The access token is invalid or expired.", Retryable: false,
			})
			return
		}
		if err != nil {
			middleware.logger.WarnContext(request.Context(), "access token could not be checked",
				"error", err, "request_id", httpx.RequestID(request.Context()))
			middleware.writeError(writer, request, http.StatusServiceUnavailable, httpx.PublicError{
				Code: authenticationUnavailableCode, Message: "Sign-in cannot be checked right now. Try again shortly.", Retryable: true,
			})
			return
		}

		next.ServeHTTP(writer, request.WithContext(context.WithValue(request.Context(), userContextKey{}, user)))
	})
}

func bearerToken(request *http.Request) (string, bool) {
	values := request.Header.Values("Authorization")
	if len(values) != 1 {
		return "", false
	}

	scheme, token, found := strings.Cut(values[0], " ")
	token = strings.TrimSpace(token)
	if !found || !strings.EqualFold(scheme, "Bearer") || token == "" {
		return "", false
	}

	return token, true
}

func (middleware *Middleware) writeError(
	writer http.ResponseWriter,
	request *http.Request,
	status int,
	publicError httpx.PublicError,
) {
	if err := httpx.WriteError(writer, request, status, publicError); err != nil {
		middleware.logger.ErrorContext(request.Context(), "write authentication error failed",
			"error", err, "code", publicError.Code, "request_id", httpx.RequestID(request.Context()))
	}
}
