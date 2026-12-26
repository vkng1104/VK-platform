package account

import (
	"errors"
	"log/slog"
	"net/http"

	"github.com/vkng1104/VK-platform/apps/api/internal/platform/auth"
	"github.com/vkng1104/VK-platform/apps/api/internal/platform/httpx"
)

const internalErrorCode = "INTERNAL_ERROR"

type Handler struct {
	authentication *auth.Middleware
	logger         *slog.Logger
}

func NewHandler(authentication *auth.Middleware, logger *slog.Logger) (*Handler, error) {
	if authentication == nil {
		return nil, errors.New("authentication middleware is required")
	}
	if logger == nil {
		logger = slog.Default()
	}

	return &Handler{authentication: authentication, logger: logger}, nil
}

func (handler *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/me", handler.authentication.RequireUser(http.HandlerFunc(handler.current)))
}

func (handler *Handler) current(writer http.ResponseWriter, request *http.Request) {
	user, found := auth.UserFromContext(request.Context())
	if !found {
		handler.logger.ErrorContext(request.Context(), "account route ran without a verified user",
			"request_id", httpx.RequestID(request.Context()))
		_ = httpx.WriteError(writer, request, http.StatusInternalServerError, httpx.PublicError{
			Code:      internalErrorCode,
			Message:   "Something went wrong. Try again later or contact support with the request ID.",
			Retryable: true,
		})
		return
	}

	if err := httpx.WriteJSON(writer, http.StatusOK, newAccountEnvelope(user)); err != nil {
		handler.logger.ErrorContext(request.Context(), "write account response failed",
			"error", err, "request_id", httpx.RequestID(request.Context()))
	}
}
