package com.aitravel.common.web;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.modules.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前登录用户上下文。由 AuthInterceptor 写入，Controller/Service 通过此工具读取。
 */
public final class CurrentUser {

    private static final ThreadLocal<Long> HOLDER = new ThreadLocal<>();
    private static final ThreadLocal<String> NAME_HOLDER = new ThreadLocal<>();
    /** 本次请求刚从数据库读出的主体（含 role/status/token_version）；不信任 JWT role。 */
    private static final ThreadLocal<User> PRINCIPAL_HOLDER = new ThreadLocal<>();
    private static final String ATTR_USER_ID = "CURRENT_USER_ID";
    private static final String ATTR_USERNAME = "CURRENT_USERNAME";

    private CurrentUser() {
    }

    public static void bind(HttpServletRequest request, Long userId, String username) {
        HOLDER.set(userId);
        NAME_HOLDER.set(username);
        PRINCIPAL_HOLDER.remove();
        if (request != null) {
            request.setAttribute(ATTR_USER_ID, userId);
        }
    }

    public static void bind(HttpServletRequest request, User principal) {
        HOLDER.set(principal.getId());
        NAME_HOLDER.set(principal.getUsername());
        PRINCIPAL_HOLDER.set(principal);
        if (request != null) {
            request.setAttribute(ATTR_USER_ID, principal.getId());
        }
    }

    public static void unbind() {
        HOLDER.remove();
        NAME_HOLDER.remove();
        PRINCIPAL_HOLDER.remove();
    }

    /** 未登录时抛 401，业务代码无需判空 */
    public static Long requireUserId() {
        Long id = HOLDER.get();
        if (id == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return id;
    }

    public static Long userIdOrNull() {
        return HOLDER.get();
    }

    public static String usernameOrNull() {
        return NAME_HOLDER.get();
    }

    /** 本次请求刚查库得到的用户主体；供治理类服务做角色授权（DB 异常由拦截器 503 失败关闭）。 */
    public static User requireUser() {
        User user = PRINCIPAL_HOLDER.get();
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    public static User userOrNull() {
        return PRINCIPAL_HOLDER.get();
    }
}
