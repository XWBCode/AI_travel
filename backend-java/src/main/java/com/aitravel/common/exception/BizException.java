package com.aitravel.common.exception;

import com.aitravel.common.api.ErrorCode;
import lombok.Getter;

@Getter
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;
    private final int httpStatus;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
        this.httpStatus = defaultStatus(errorCode);
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = defaultStatus(errorCode);
    }

    public static BizException of(ErrorCode errorCode) {
        return new BizException(errorCode);
    }

    /**
     * 传输层状态码也一并返回，前端拦截器可据此做统一跳转（例如 401 跳登录）。
     */
    private static int defaultStatus(ErrorCode errorCode) {
        return switch (errorCode) {
            case UNAUTHORIZED, TOKEN_INVALID -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND, PLAN_NOT_FOUND, SESSION_NOT_FOUND, ADMIN_ROLE_REQUEST_NOT_FOUND,
                 COMMUNITY_REPORT_NOT_FOUND, COMMUNITY_APPEAL_NOT_FOUND,
                 MODERATION_ACTION_NOT_FOUND -> 404;
            case RATE_LIMITED -> 429;
            case ADMIN_INSUFFICIENT_REVIEWERS, ADMIN_ROLE_REQUEST_STATE_INVALID,
                 ADMIN_ROLE_REQUEST_ACTIVE, COMMUNITY_REPORT_STATE_INVALID,
                 COMMUNITY_REPORT_DUPLICATE, COMMUNITY_APPEAL_STATE_INVALID,
                 COMMUNITY_APPEAL_DEADLINE_EXPIRED, COMMUNITY_APPEAL_ALREADY_EXISTS,
                 MODERATION_TARGET_STATE_INVALID, ACCOUNT_DELETION_ALREADY_PENDING,
                 ACCOUNT_DELETION_NOT_PENDING, ACCOUNT_DELETION_EXPIRED -> 409;
            case ADMIN_INVITE_INVALID, ADMIN_REVIEWER_CONFLICT, MODERATION_CONFLICT_OF_INTEREST,
                 REAUTH_FAILED -> 403;
            case EXPORT_LINK_INVALID -> 410;
            case COMMUNITY_REPORT_TARGET_INVALID -> 400;
            case AUTH_BACKEND_UNAVAILABLE -> 503;
            case AI_SERVICE_UNAVAILABLE, EXTERNAL_API_ERROR -> 502;
            default -> 200;
        };
    }
}
