package com.aitravel.common.web;

import com.aitravel.common.api.ErrorCode;
import com.aitravel.common.api.Result;
import com.aitravel.common.exception.BizException;
import com.aitravel.common.exception.GlobalExceptionHandler;
import com.aitravel.modules.auth.JwtTokenProvider;
import com.aitravel.modules.user.entity.User;
import com.aitravel.modules.user.mapper.UserMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * S2-2 fail-closed 鉴权：
 * 每次请求按库内 role/status/token_version 建主体；DB 异常转 503 专用码，绝不回退 JWT 旧角色。
 */
@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    @Mock
    private JwtTokenProvider jwtTokenProvider;
    @Mock
    private UserMapper userMapper;
    @Mock
    private HttpServletRequest request;
    @Mock
    private HttpServletResponse response;

    private AuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new AuthInterceptor(jwtTokenProvider, userMapper);
    }

    @AfterEach
    void tearDown() {
        CurrentUser.unbind();
    }

    @Test
    @DisplayName("有效 JWT + 库内用户：主体取数据库 role/status/token_version，而非 JWT 声明")
    void bindsFreshDatabasePrincipal() {
        Claims claims = claimWithVersion(2);
        when(request.getHeader("Authorization")).thenReturn("Bearer tok");
        when(jwtTokenProvider.parse("tok")).thenReturn(claims);
        when(jwtTokenProvider.getUserId(claims)).thenReturn(100L);
        when(userMapper.selectById(100L)).thenReturn(user(100L, "ADMIN", 0, 2));

        assertTrue(interceptor.preHandle(request, response, new Object()));

        User principal = CurrentUser.requireUser();
        assertEquals(100L, principal.getId());
        assertEquals("ADMIN", principal.getRole());
        assertEquals(2, principal.getTokenVersion());
        assertSame(principal, CurrentUser.userOrNull());
    }

    @Test
    @DisplayName("旧 JWT 无 ver 视为 0；库内版本 0 时兼容通过")
    void legacyTokenWithoutVerIsZero() {
        Claims claims = mock(Claims.class);
        when(claims.get("ver")).thenReturn(null);
        when(request.getHeader("Authorization")).thenReturn("Bearer legacy");
        when(jwtTokenProvider.parse("legacy")).thenReturn(claims);
        when(jwtTokenProvider.getUserId(claims)).thenReturn(100L);
        when(userMapper.selectById(100L)).thenReturn(user(100L, "USER", 0, 0));

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals("USER", CurrentUser.requireUser().getRole());
    }

    @Test
    @DisplayName("token_version 不匹配（撤权后旧 JWT）→ 401/20002，主体不被绑定")
    void versionMismatchRejected() {
        Claims claims = claimWithVersion(0);
        stubParse(claims);
        when(userMapper.selectById(100L)).thenReturn(user(100L, "ADMIN", 0, 1));

        BizException e = assertThrows(BizException.class,
                () -> interceptor.preHandle(request, response, new Object()));

        assertEquals(ErrorCode.TOKEN_INVALID, e.getErrorCode());
        assertEquals(401, e.getHttpStatus());
        assertNull(CurrentUser.userOrNull());
    }

    @Test
    @DisplayName("账号禁用 → 401/20002；已删除/缺失用户同")
    void disabledOrMissingUserRejected() {
        Claims claims = claimWithVersion(0);
        stubParse(claims);
        when(userMapper.selectById(100L))
                .thenReturn(user(100L, "ADMIN", 1, 0))
                .thenReturn(null);

        BizException disabled = assertThrows(BizException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertEquals(ErrorCode.TOKEN_INVALID, disabled.getErrorCode());
        assertNull(CurrentUser.userOrNull());

        BizException missing = assertThrows(BizException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertEquals(ErrorCode.TOKEN_INVALID, missing.getErrorCode());
        assertNull(CurrentUser.userOrNull());
    }

    @Test
    @DisplayName("数据库异常必须失败关闭：AUTH_BACKEND_UNAVAILABLE(50301) + HTTP 503，不授权")
    void databaseFailureFailsClosedWith503() {
        Claims claims = claimWithVersion(0);
        stubParse(claims);
        when(userMapper.selectById(100L)).thenThrow(new RuntimeException("db down"));

        BizException e = assertThrows(BizException.class,
                () -> interceptor.preHandle(request, response, new Object()));

        assertEquals(ErrorCode.AUTH_BACKEND_UNAVAILABLE, e.getErrorCode());
        assertEquals(503, e.getHttpStatus());
        assertNull(CurrentUser.userOrNull());
        // 统一异常处理将专用码映射为 HTTP 503，而不是回退到 JWT role
        ResponseEntity<Result<Void>> resp = new GlobalExceptionHandler().handleBiz(e, request);
        assertEquals(503, resp.getStatusCode().value());
        assertNotNull(resp.getBody());
        assertEquals(50301, resp.getBody().getCode());
    }

    private Claims claimWithVersion(Integer version) {
        Claims claims = mock(Claims.class);
        // 账号禁用/DB 异常分支在读取 ver 之前就已失败关闭
        lenient().when(claims.get("ver")).thenReturn(version);
        return claims;
    }

    private void stubParse(Claims claims) {
        when(request.getHeader("Authorization")).thenReturn("Bearer tok");
        when(jwtTokenProvider.parse("tok")).thenReturn(claims);
        when(jwtTokenProvider.getUserId(claims)).thenReturn(100L);
    }

    private User user(long id, String role, int status, int tokenVersion) {
        User u = new User();
        u.setId(id);
        u.setUsername("u" + id);
        u.setRole(role);
        u.setStatus(status);
        u.setTokenVersion(tokenVersion);
        return u;
    }
}
