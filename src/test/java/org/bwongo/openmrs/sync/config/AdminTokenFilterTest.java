package org.bwongo.openmrs.sync.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class AdminTokenFilterTest {

    @Test
    void allowsPostBundleRequestThroughToControllerWithoutAdminToken() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setAdminToken("a-real-admin-token-for-this-test");
        AdminTokenFilter filter = new AdminTokenFilter(properties);
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/api/v1/peers/site-a/bundles");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isSameAs(request);
    }

    @Test
    void continuesToProtectOtherAdminEndpoints() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setAdminToken("a-real-admin-token-for-this-test");
        AdminTokenFilter filter = new AdminTokenFilter(properties);
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/peers");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void doesNotExemptNonPostBundleRequests() throws Exception {
        SyncProperties properties = new SyncProperties();
        properties.setAdminToken("a-real-admin-token-for-this-test");
        AdminTokenFilter filter = new AdminTokenFilter(properties);
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/peers/site-a/bundles");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
    }
}
