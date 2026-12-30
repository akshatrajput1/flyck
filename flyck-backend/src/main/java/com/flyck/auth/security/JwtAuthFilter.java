package com.flyck.auth.security;

import java.io.IOException;
import java.util.List;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(7).trim();
        try {
            Claims claims = jwtService.extractAllClaims(token);
            String typ = claims.get("typ", String.class);
            if ((typ == null || "access".equals(typ)) && jwtService.isClaimsActive(claims)) {
                String email = claims.getSubject();
                String role = claims.get("role", String.class);

                Number userIdNum = claims.get("userId", Number.class);
                Number storeIdNum = claims.get("storeId", Number.class);

                request.setAttribute("userId", userIdNum != null ? userIdNum.longValue() : null);
                request.setAttribute("role", role);
                request.setAttribute("storeId", storeIdNum != null ? storeIdNum.longValue() : null);
                request.setAttribute("jwtJti", claims.getId());

                if (role != null && userIdNum != null) {
                    var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
                    var authToken = new UsernamePasswordAuthenticationToken(email, null, authorities);
                    authToken.setDetails(claims);
                    SecurityContextHolder.getContext().setAuthentication(authToken);
                }
            }
        } catch (JwtException | IllegalArgumentException ignored) {
            // Invalid/expired/revoked token leaves SecurityContext empty -> protected routes return 401
        }

        filterChain.doFilter(request, response);
    }
}
