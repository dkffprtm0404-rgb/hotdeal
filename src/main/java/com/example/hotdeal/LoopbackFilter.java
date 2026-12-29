package com.example.hotdeal;

import java.io.IOException;
import java.util.Set;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class LoopbackFilter extends OncePerRequestFilter {

    static final String PUBLIC_VIEW = "publicView";
    private static final Set<String> PUBLIC_ROUTES =
            Set.of("/", "/used", "/api/deals", "/app.mjs", "/alerts.mjs", "/used.mjs", "/styles.css",
                    "/favicon.ico", "/brand-mark.svg");
    private static final Pattern TOSS_DEAL_ROUTE = Pattern.compile("/api/toss/[0-9]{1,16}/(?:history|purchase)");
    private static final String USED_DETAIL = "/used/";
    private static final String USED_MEDIA = "/used-media/";
    private static final String CONTENT_SECURITY_POLICY = "default-src 'self'; img-src 'self' "
            + DealEvidence.imageSources() + "; base-uri 'none'; frame-ancestors 'none'; form-action 'self'; object-src 'none'";
    private final String publicHost;

    LoopbackFilter(@Value("${hotdeal.public-host:}") String publicHost) {
        this.publicHost = publicHost.strip();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var host = request.getServerName();
        var method = request.getMethod();
        var path = request.getRequestURI();
        var usedDetail = path.startsWith(USED_DETAIL) && UsedMarket.validId(path.substring(USED_DETAIL.length()));
        var usedPhoto = path.startsWith(USED_MEDIA) && UsedMarket.validPhoto(path.substring(USED_MEDIA.length()));
        var tossAction = "GET".equals(method) && TOSS_DEAL_ROUTE.matcher(path).matches();
        var forwarded = request.getHeader("Forwarded") != null || request.getHeader("X-Forwarded-For") != null
                || request.getHeader("X-Forwarded-Host") != null || request.getHeader("X-Forwarded-Proto") != null;
        var local = !forwarded && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host));
        if (!local && (publicHost.isEmpty() || !publicHost.equalsIgnoreCase(host)
                || !("GET".equals(method) || "HEAD".equals(method))
                || !(PUBLIC_ROUTES.contains(path) || usedDetail || usedPhoto || tossAction))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (!local) request.setAttribute(PUBLIC_VIEW, true);
        if ("POST".equals(method)) {
            var origin = request.getHeader("Origin");
            var expected = request.getScheme() + "://" + request.getHeader("Host");
            if ((origin != null && !origin.equalsIgnoreCase(expected))
                    || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        if (path.startsWith("/api/") || path.equals("/used") || usedDetail) response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
    }
}
