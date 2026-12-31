package com.flyck.ai.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

@Service
public class SsrfSafeScraperService {

    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_BODY_BYTES = 1_000_000;
    private static final int MAX_HEADER_BYTES = 16_384;
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 6_000;

    public InetAddress[] validatePublicHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Recipe URL cannot be blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid URL syntax");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Only http and https recipe URLs are permitted");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("URLs containing credentials/userinfo are not permitted");
        }
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) {
            throw new IllegalArgumentException("Only standard HTTP/HTTPS ports (80/443) are permitted");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL must include a valid host");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost) || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal") || lowerHost.endsWith(".localhost")) {
            throw new IllegalArgumentException("Blocked private/local hostname: " + host);
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Unable to resolve host: " + host);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("Host did not resolve to any IP address");
        }
        for (InetAddress addr : addresses) {
            if (isBlockedAddress(addr)) {
                throw new IllegalArgumentException("SSRF protection blocked private or reserved IP address for host: " + host);
            }
        }
        return addresses;
    }

    public boolean isBlockedAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isMulticastAddress()
                || addr.isSiteLocalAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (addr instanceof Inet4Address && raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 0.0.0.0/8, 10.0.0.0/8, 127.0.0.0/8, 169.254.0.0/16, 172.16.0.0/12, 192.168.0.0/16, 100.64.0.0/10
            if (b0 == 0 || b0 == 10 || b0 == 127) {
                return true;
            }
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            if (b0 == 172 && b1 >= 16 && b1 <= 31) {
                return true;
            }
            if (b0 == 192 && b1 == 168) {
                return true;
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
            return b0 >= 224;
        }
        if (addr instanceof Inet6Address && raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // fc00::/7 Unique Local Addresses
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
            // fe80::/10 Link-Local Unicast (explicit, independent of JDK heuristics)
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
                return true;
            }
            // 2002::/16 6to4 (can embed IPv4 private addresses)
            if (b0 == 0x20 && b1 == 0x02) {
                return true;
            }
            // 64:ff9b::/96 NAT64 (can embed IPv4 private addresses)
            if (b0 == 0x00 && b1 == 0x64 && (raw[2] & 0xFF) == 0xFF && (raw[3] & 0xFF) == 0x9B) {
                return true;
            }
            // ::ffff:0:0/96 IPv4-mapped IPv6
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (raw[i] != 0) {
                    mapped = false;
                    break;
                }
            }
            if (mapped && (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF) {
                try {
                    InetAddress v4 = InetAddress.getByAddress(new byte[]{raw[12], raw[13], raw[14], raw[15]});
                    return isBlockedAddress(v4);
                } catch (Exception ex) {
                    return true;
                }
            }
        }
        return false;
    }

    public String scrapeRecipeText(String rawUrl) {
        String current = rawUrl.trim();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            InetAddress[] validatedIps = validatePublicHttpUrl(current);
            URI uri = URI.create(current);
            try {
                RawHttpResponse res = fetchWithPinnedAddress(uri, validatedIps[0]);
                if (res.statusCode >= 300 && res.statusCode < 400) {
                    String next = res.headers.get("location");
                    if (next == null || next.isBlank()) {
                        throw new IllegalStateException("Redirect missing Location header");
                    }
                    current = uri.resolve(next).toString();
                    continue;
                }
                String ct = res.headers.getOrDefault("content-type", "").toLowerCase(Locale.ROOT);
                if (!ct.isEmpty() && !ct.contains("text/html") && !ct.contains("text/plain")
                        && !ct.contains("application/xhtml+xml")) {
                    throw new IllegalArgumentException("Recipe URL must return HTML or plain text content");
                }
                Document doc = Jsoup.parse(new String(res.body, StandardCharsets.UTF_8), current);
                String title = doc.title();
                String bodyText = doc.body() != null ? doc.body().text() : "";
                if (bodyText.length() > 2500) {
                    bodyText = bodyText.substring(0, 2500);
                }
                return title + "\n" + bodyText;
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to fetch recipe page", ex);
            }
        }
        throw new IllegalStateException("Too many HTTP redirects while fetching recipe URL");
    }

    /**
     * Connects directly to the pre-validated IP address (eliminating DNS rebinding TOCTOU)
     * while preserving TLS SNI and HTTPS hostname certificate verification.
     */
    private RawHttpResponse fetchWithPinnedAddress(URI uri, InetAddress pinnedIp) throws IOException {
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (https ? 443 : 80);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            path += "?" + uri.getRawQuery();
        }
        String hostHeader = (uri.getPort() > 0) ? host + ":" + port : host;

        try (Socket rawSocket = new Socket()) {
            rawSocket.connect(new InetSocketAddress(pinnedIp, port), CONNECT_TIMEOUT_MS);
            rawSocket.setSoTimeout(READ_TIMEOUT_MS);

            Socket activeSocket = rawSocket;
            if (https) {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) factory.createSocket(rawSocket, host, port, true);
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                params.setServerNames(List.of(new SNIHostName(host)));
                ssl.setSSLParameters(params);
                ssl.startHandshake();
                activeSocket = ssl;
            }

            OutputStream out = activeSocket.getOutputStream();
            String request = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + "User-Agent: FlyckRecipeBot/1.0\r\n"
                    + "Accept: text/html,text/plain;q=0.9\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            return readHttpResponse(activeSocket.getInputStream());
        }
    }

    private RawHttpResponse readHttpResponse(InputStream in) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int headerEnd = -1;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BODY_BYTES + MAX_HEADER_BYTES) {
                throw new IOException("Response exceeds maximum allowed size");
            }
            raw.write(buf, 0, n);
            if (headerEnd < 0) {
                headerEnd = findHeaderEnd(raw.toByteArray());
                if (headerEnd < 0 && total > MAX_HEADER_BYTES) {
                    throw new IOException("HTTP response headers exceed maximum allowed size");
                }
            }
        }
        byte[] bytes = raw.toByteArray();
        int split = headerEnd >= 0 ? headerEnd : findHeaderEnd(bytes);
        if (split < 0) {
            throw new IOException("Malformed HTTP response");
        }
        if (split > MAX_HEADER_BYTES) {
            throw new IOException("HTTP response headers exceed maximum allowed size");
        }
        String headerText = new String(bytes, 0, split, StandardCharsets.ISO_8859_1);
        String[] lines = headerText.split("\r\n");
        if (lines.length == 0) {
            throw new IOException("Empty HTTP status line");
        }
        String[] statusParts = lines[0].split(" ");
        int statusCode = statusParts.length >= 2 ? Integer.parseInt(statusParts[1]) : 500;
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(
                        lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim());
            }
        }
        int bodyStart = split + 4;
        int bodyLen = Math.min(MAX_BODY_BYTES, Math.max(0, bytes.length - bodyStart));
        byte[] body = new byte[bodyLen];
        System.arraycopy(bytes, bodyStart, body, 0, bodyLen);
        if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
            body = decodeChunked(body);
        }
        return new RawHttpResponse(statusCode, headers, body);
    }

    private int findHeaderEnd(byte[] data) {
        for (int i = 0; i <= data.length - 4; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private byte[] decodeChunked(byte[] chunked) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < chunked.length) {
            int lineEnd = -1;
            for (int i = pos; i < chunked.length - 1; i++) {
                if (chunked[i] == '\r' && chunked[i + 1] == '\n') {
                    lineEnd = i;
                    break;
                }
            }
            if (lineEnd < 0) {
                break;
            }
            String sizeStr = new String(chunked, pos, lineEnd - pos, StandardCharsets.US_ASCII).split(";")[0].trim();
            int size;
            try {
                size = Integer.parseInt(sizeStr, 16);
            } catch (NumberFormatException ex) {
                break;
            }
            if (size <= 0) {
                break;
            }
            int start = lineEnd + 2;
            int copy = Math.min(size, chunked.length - start);
            if (copy <= 0) {
                break;
            }
            out.write(chunked, start, copy);
            pos = start + copy + 2;
        }
        return out.toByteArray();
    }

    private record RawHttpResponse(int statusCode, Map<String, String> headers, byte[] body) {}
}
