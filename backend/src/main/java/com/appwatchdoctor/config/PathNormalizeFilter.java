package com.appwatchdoctor.config;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Health Auto Export sometimes stores the webhook URL with a trailing space
 * (".../api/v1/ingest "), which arrives as "/api/v1/ingest%20" and would 404.
 * This filter trims trailing whitespace / %20 / %09 from the request path before routing.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PathNormalizeFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String uri = req.getRequestURI();
        String trimmed = trimTrailingSpace(uri);
        if (!trimmed.equals(uri)) {
            HttpServletRequest wrapped = new HttpServletRequestWrapper(req) {
                @Override
                public String getRequestURI() {
                    return trimmed;
                }

                @Override
                public StringBuffer getRequestURL() {
                    StringBuffer sb = new StringBuffer();
                    sb.append(getScheme()).append("://").append(getServerName());
                    int port = getServerPort();
                    if (("http".equals(getScheme()) && port != 80) || ("https".equals(getScheme()) && port != 443)) {
                        sb.append(':').append(port);
                    }
                    sb.append(trimmed);
                    return sb;
                }
            };
            chain.doFilter(wrapped, res);
        } else {
            chain.doFilter(req, res);
        }
    }

    private static String trimTrailingSpace(String uri) {
        if (uri == null) return "";
        String u = uri;
        boolean changed = true;
        while (changed) {
            changed = false;
            if (u.endsWith("%20") || u.endsWith("%09")) {
                u = u.substring(0, u.length() - 3);
                changed = true;
            } else if (u.endsWith(" ") || u.endsWith("\t")) {
                u = u.substring(0, u.length() - 1);
                changed = true;
            }
        }
        return u;
    }
}
