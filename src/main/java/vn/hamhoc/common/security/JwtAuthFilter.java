package vn.hamhoc.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import vn.hamhoc.auth.repository.UserRepository;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

public class JwtAuthFilter extends OncePerRequestFilter {

    public static final String LOCKED_ACCOUNT_DELETE = "vn.hamhoc.common.security.JwtAuthFilter.lockedDelete";

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    private final UserRepository users;

    public JwtAuthFilter(JwtService jwtService, UserRepository users) {
        this.jwtService = jwtService;
        this.users = users;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (header != null && header.regionMatches(
                true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            String token = header.substring(BEARER_PREFIX.length());
            jwtService.readAccessToken(token).ifPresent(claims -> {
                var user = users.findById(claims.userId());
                if (user != null && "active".equals(user.status())) {
                    authenticate(new AuthUser(user.id(), user.role(), user.guest()));
                } else if (user != null && "locked".equals(user.status())
                        && "DELETE".equals(request.getMethod())
                        && (request.getContextPath() + "/v1/me").equals(request.getRequestURI())) {
                    // Deletion is allowed from a still-valid token without authenticating a locked user globally.
                    request.setAttribute(LOCKED_ACCOUNT_DELETE, user.id());
                }
            });
        }

        filterChain.doFilter(request, response);
    }

    private void authenticate(AuthUser user) {
        var authority = new SimpleGrantedAuthority(
                "ROLE_" + user.role().toUpperCase(Locale.ROOT));
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(authority));

        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }
}