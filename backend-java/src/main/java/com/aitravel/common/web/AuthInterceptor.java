package com.aitravel.common.web;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.exception.BizException;
import com.aitravel.modules.auth.JwtTokenProvider;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Objects;

/**
 * 认证拦截器：校验 Authorization: Bearer <token>。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtTokenProvider jwtTokenProvider;
    private final UserMapper userMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 预检请求直接放行
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        String token = authorization.substring(7).trim();
        Claims claims;
        try {
            claims = jwtTokenProvider.parse(token);
        } catch (Exception e) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        Long userId = jwtTokenProvider.getUserId(claims);
        User user;
        try {
            // 每次请求查库，不信任 JWT 中的 role；DB 故障必须失败关闭为 503，不得回退旧角色
            user = userMapper.selectById(userId);
        } catch (RuntimeException e) {
            log.error("认证用户查询失败（失败关闭） userId={} error={}", userId, e.getClass().getSimpleName());
            throw new BizException(ErrorCode.AUTH_BACKEND_UNAVAILABLE);
        }
        if (user == null || user.getStatus() == null || user.getStatus() != 0) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        Object verClaim = claims.get("ver");
        int tokenVersion;
        if (verClaim == null) {
            tokenVersion = 0; // 兼容迁移前签发的旧 JWT；V10 后所有用户初始 token_version=0
        } else if (verClaim instanceof Number number) {
            tokenVersion = number.intValue();
        } else {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        int actualVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        if (!Objects.equals(tokenVersion, actualVersion)) {
            throw new BizException(ErrorCode.TOKEN_INVALID);
        }
        CurrentUser.bind(request, user);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        CurrentUser.unbind();
    }
}
