package vn.hamhoc.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import vn.hamhoc.common.config.AppProperties;
import vn.hamhoc.common.error.ErrorResponse;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AppVersionFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AppVersionFilter.class);

    private final AppVersion minimumVersion;
    private final JsonMapper jsonMapper;

    public AppVersionFilter(AppProperties properties, JsonMapper jsonMapper) {
        this.minimumVersion = AppVersion.parse(properties.minVersion());
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.equals("/actuator") || path.startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader("X-App-Version");
        if (header == null) {
            filterChain.doFilter(request, response);
            return;
        }

        AppVersion clientVersion;
        try {
            clientVersion = AppVersion.parse(header);
        } catch (IllegalArgumentException exception) {
            log.warn("Ignoring malformed X-App-Version header");
            filterChain.doFilter(request, response);
            return;
        }

        if (clientVersion.compareTo(minimumVersion) < 0) {
            writeError(response, HttpStatus.UPGRADE_REQUIRED, "upgrade_required",
                    "Vui lòng cập nhật ứng dụng để tiếp tục học");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private void writeError(
            HttpServletResponse response,
            HttpStatus status,
            String code,
            String message
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(jsonMapper.writeValueAsString(ErrorResponse.of(code, message)));
    }
}
