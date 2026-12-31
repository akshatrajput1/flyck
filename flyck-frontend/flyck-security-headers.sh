#!/bin/sh
# Generates /etc/nginx/snippets/security-headers.conf at container start.
# A location that declares any add_header drops all server-level add_header directives,
# so every location with its own Cache-Control re-includes this shared snippet.
set -eu

SNIPPET_DIR="/etc/nginx/snippets"
SNIPPET_FILE="$SNIPPET_DIR/security-headers.conf"
ORIGIN="${MEDIA_PUBLIC_ORIGIN:-}"

if [ -n "$ORIGIN" ]; then
    # Must be an explicit https:// origin without wildcards, whitespace, quotes or semicolons,
    # matching the backend SecurityConfig validation before it is injected into CSP img-src.
    if ! printf '%s' "$ORIGIN" | grep -Eq '^https://[][A-Za-z0-9._:/-]+$'; then
        echo "ERROR: MEDIA_PUBLIC_ORIGIN must be an explicit https:// origin without wildcards (got: $ORIGIN)" >&2
        exit 1
    fi
    ORIGIN=$(printf '%s' "$ORIGIN" | sed 's:/*$::')
    IMG_SRC="img-src 'self' data: blob: https://*.tile.openstreetmap.org https://checkout.razorpay.com ${ORIGIN}"
else
    IMG_SRC="img-src 'self' data: blob: https://*.tile.openstreetmap.org https://checkout.razorpay.com"
fi

mkdir -p "$SNIPPET_DIR"
cat > "$SNIPPET_FILE" <<EOF
# Generated at container start by 40-flyck-security-headers.sh. Do not edit in the image.
add_header X-Content-Type-Options "nosniff" always;
add_header X-Frame-Options "DENY" always;
add_header Referrer-Policy "strict-origin-when-cross-origin" always;
add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
add_header Permissions-Policy "geolocation=(self), camera=(self), microphone=()" always;
add_header Content-Security-Policy "default-src 'self'; script-src 'self' https://checkout.razorpay.com; style-src 'self' https://fonts.googleapis.com 'unsafe-inline'; font-src 'self' https://fonts.gstatic.com; ${IMG_SRC}; frame-src 'self' https://api.razorpay.com https://checkout.razorpay.com; media-src 'self' blob:; connect-src 'self' wss: ws: https://router.project-osrm.org https://api.razorpay.com https://lumberjack.razorpay.com; frame-ancestors 'none'; base-uri 'self'; object-src 'none'" always;
EOF
