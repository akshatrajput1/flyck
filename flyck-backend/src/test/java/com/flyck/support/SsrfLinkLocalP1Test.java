package com.flyck.support;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

import com.flyck.ai.service.SsrfSafeScraperService;

class SsrfLinkLocalP1Test {

    private final SsrfSafeScraperService service = new SsrfSafeScraperService();

    @Test
    void blocksIpv6LinkLocalFe80ToFebfRange() throws Exception {
        assertThat(service.isBlockedAddress(InetAddress.getByName("fe80::1"))).isTrue();
        assertThat(service.isBlockedAddress(InetAddress.getByName("fe80::dead:beef"))).isTrue();
        assertThat(service.isBlockedAddress(InetAddress.getByName("fe9f::1"))).isTrue();
        assertThat(service.isBlockedAddress(InetAddress.getByName("fea0::1"))).isTrue();
        assertThat(service.isBlockedAddress(InetAddress.getByName("febf::1"))).isTrue();
    }

    @Test
    void allowsPublicIpv6AndIpv4Addresses() throws Exception {
        assertThat(service.isBlockedAddress(InetAddress.getByName("2606:4700:4700::1111"))).isFalse();
        assertThat(service.isBlockedAddress(InetAddress.getByName("93.184.216.34"))).isFalse();
        assertThat(service.isBlockedAddress(InetAddress.getByName("8.8.8.8"))).isFalse();
    }

    @Test
    void rejectsDirectFe80UrlViaPublicUrlValidation() throws Exception {
        try {
            service.validatePublicHttpUrl("http://[fe80::1]/recipe");
            org.assertj.core.api.Assertions.fail("Expected SSRF block for fe80::/10 IPv6 literal");
        } catch (IllegalArgumentException ex) {
            assertThat(ex.getMessage()).contains("SSRF protection blocked");
        }
    }
}
