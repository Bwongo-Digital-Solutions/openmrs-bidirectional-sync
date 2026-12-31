package org.bwongo.openmrs.sync.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;

@Component
public class AdminTokenFilter extends OncePerRequestFilter {
    private final SyncProperties props;

    public AdminTokenFilter(SyncProperties props) {
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        boolean peerDelivery = "POST".equalsIgnoreCase(request.getMethod())
                && path.matches(".*/api/v1/peers/[^/]+/events");
        boolean peerBundle = "POST".equalsIgnoreCase(request.getMethod())
                && path.matches(".*/api/v1/peers/[^/]+/bundles");
        boolean connectorIngestion = "POST".equalsIgnoreCase(request.getMethod())
                && (path.matches(".*/api/v1/connectors/[^/]+/events")
                || path.equals("/api/v1/adapters/openmrs/events"));
        boolean publicDashboardAsset = "GET".equalsIgnoreCase(request.getMethod())
                && (path.equals("/") || path.equals("/index.html") || path.equals("/favicon.ico")
                || path.startsWith("/static/"));
        return publicDashboardAsset || path.startsWith("/actuator/health") || peerDelivery || peerBundle || connectorIngestion;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                   FilterChain chain) throws ServletException, IOException {
        String token = props.getAdminToken();
        if (token == null || token.isBlank() || "local-development-only".equals(token)
                || !("Bearer " + token).equals(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }
}
