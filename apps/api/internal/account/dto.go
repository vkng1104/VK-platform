package account

import "github.com/vkng1104/VK-platform/apps/api/internal/platform/auth"

type accountResponse struct {
	ID                    string   `json:"id"`
	SessionID             string   `json:"session_id"`
	AuthenticationMethods []string `json:"authentication_methods"`
}

type accountEnvelope struct {
	Account accountResponse `json:"account"`
}

func newAccountEnvelope(user auth.User) accountEnvelope {
	methods := user.AuthenticationMethods
	if methods == nil {
		methods = []string{}
	}

	return accountEnvelope{Account: accountResponse{
		ID:                    user.AccountID.String(),
		SessionID:             user.SessionID.String(),
		AuthenticationMethods: methods,
	}}
}
