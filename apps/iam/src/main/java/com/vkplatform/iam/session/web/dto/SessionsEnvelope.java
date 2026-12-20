package com.vkplatform.iam.session.web.dto;

import com.vkplatform.iam.platform.web.PageMetadata;

import java.util.List;

public record SessionsEnvelope(
        List<SessionResponse> sessions,
        PageMetadata page
) {
    public SessionsEnvelope {
        sessions = List.copyOf(sessions);
    }
}
