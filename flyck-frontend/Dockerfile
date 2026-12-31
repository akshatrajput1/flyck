# Multi-stage production build for Flyck Frontend (React 19 + Vite -> unprivileged Nginx)
FROM node:22-alpine AS build
WORKDIR /app

ARG VITE_API_URL=/api/v1
ARG VITE_WS_URL=
ARG VITE_MEDIA_BASE_URL=/images/products
ARG VITE_OSRM_URL=https://router.project-osrm.org
ARG VITE_DEMO_MODE=false

ENV VITE_API_URL=$VITE_API_URL \
    VITE_WS_URL=$VITE_WS_URL \
    VITE_MEDIA_BASE_URL=$VITE_MEDIA_BASE_URL \
    VITE_OSRM_URL=$VITE_OSRM_URL \
    VITE_DEMO_MODE=$VITE_DEMO_MODE

COPY package.json package-lock.json ./
RUN npm ci

COPY . .
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.27-alpine AS runtime
# Optional extra https:// image origin (R2/CDN) appended to Nginx CSP img-src to match backend SecurityConfig
ENV MEDIA_PUBLIC_ORIGIN=""
RUN mkdir -p /etc/nginx/templates /etc/nginx/snippets \
    && chown -R nginx:nginx /etc/nginx/templates /etc/nginx/conf.d /etc/nginx/snippets
COPY --chown=nginx:nginx nginx.conf /etc/nginx/templates/default.conf.template
COPY --chown=nginx:nginx flyck-security-headers.sh /docker-entrypoint.d/40-flyck-security-headers.sh
RUN chmod 0755 /docker-entrypoint.d/40-flyck-security-headers.sh
COPY --from=build --chown=nginx:nginx /app/dist /usr/share/nginx/html

USER nginx
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
