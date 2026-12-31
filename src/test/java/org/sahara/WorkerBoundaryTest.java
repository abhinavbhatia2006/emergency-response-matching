package org.sahara;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class WorkerBoundaryTest {
    private final WorkerBoundary boundary = new WorkerBoundary();

    @Test
    void forwardsOnlyReadOnlyProbeAndMetricsPaths() throws Exception {
        for (String path : new String[]{"/actuator/health/liveness", "/actuator/health/readiness", "/actuator/prometheus"}) {
            MockFilterChain chain = new MockFilterChain();
            var request = new MockHttpServletRequest("GET", path);
            boundary.doFilter(request, new MockHttpServletResponse(), chain);
            assertSame(request, chain.getRequest());
            assertDenied("POST", path);
        }
    }

    @Test
    void refusesApplicationAndOtherManagementTraffic() throws Exception {
        for (String path : new String[]{"/", "/api/mail", "/api/openapi", "/actuator/health", "/actuator/prometheus/other"}) {
            assertDenied("GET", path);
            assertDenied("POST", path);
        }
    }

    private void assertDenied(String method, String path) throws Exception {
        var chain = new MockFilterChain();
        var response = new MockHttpServletResponse();
        boundary.doFilter(new MockHttpServletRequest(method, path), response, chain);
        assertEquals(404, response.getStatus());
        assertNull(chain.getRequest());
    }
}
