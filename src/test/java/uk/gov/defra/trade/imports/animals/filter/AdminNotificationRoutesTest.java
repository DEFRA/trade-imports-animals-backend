package uk.gov.defra.trade.imports.animals.filter;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

class AdminNotificationRoutesTest {

    private static final String REF = "GBN-AG-26-ABC001";

    @ParameterizedTest
    @CsvSource({
        "DELETE, /notifications",
        "DELETE, /notifications/all",
        "GET,    /notifications/reference-numbers",
        "GET,    /notifications/GBN-AG-26-ABC001/outbox-events",
        "POST,   /notifications/GBN-AG-26-ABC001/replay"
    })
    void isAdminNotificationRoute_shouldHoldForEveryRouteAnAdminCallerUses(String method, String path) {
        assertThat(AdminNotificationRoutes.isAdminNotificationRoute(request(method, path))).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "GET,  /notifications",
        "POST, /notifications",
        "GET,  /notifications/GBN-AG-26-ABC001/fulfilments",
        "POST, /notifications/GBN-AG-26-ABC001/soft-delete",
        "POST, /notifications/GBN-AG-26-ABC001/submit",
        "GET,  /document-uploads/anything",
        "GET,  /actuator/health"
    })
    void isAdminNotificationRoute_shouldNotHoldForATraderRoute(String method, String path) {
        assertThat(AdminNotificationRoutes.isAdminNotificationRoute(request(method, path))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "DELETE, /notifications",
        "DELETE, /notifications/all",
        "DELETE, /notifications/anything-added-later",
        "POST,   /notifications/GBN-AG-26-ABC001/replay"
    })
    void isSecretProtectedRoute_shouldHoldForEveryDestructiveRoute(String method, String path) {
        assertThat(AdminNotificationRoutes.isSecretProtectedRoute(request(method, path))).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "GET,    /notifications/reference-numbers",
        "GET,    /notifications/GBN-AG-26-ABC001/outbox-events",
        "GET,    /notifications",
        "POST,   /notifications",
        "GET,    /notifications/GBN-AG-26-ABC001/replay",
        "DELETE, /actuator/health"
    })
    void isSecretProtectedRoute_shouldNotHoldWithoutBothTheMethodAndThePath(String method, String path) {
        assertThat(AdminNotificationRoutes.isSecretProtectedRoute(request(method, path))).isFalse();
    }

    @Test
    void pathWithinApplication_shouldUseTheServletPath_whenTheContainerSetsOne() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/notifications");
        request.setServletPath("/notifications");
        request.setContextPath("/ignored");

        assertThat(AdminNotificationRoutes.pathWithinApplication(request)).isEqualTo("/notifications");
    }

    @Test
    void pathWithinApplication_shouldDropTheContextPath_whenThereIsNoServletPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/animals/notifications/all");
        request.setServletPath("");
        request.setContextPath("/animals");

        assertThat(AdminNotificationRoutes.pathWithinApplication(request)).isEqualTo("/notifications/all");
    }

    @Test
    void pathWithinApplication_shouldUseTheWholeUri_whenThereIsNeitherServletPathNorContextPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/notifications/all");
        request.setServletPath("");
        request.setContextPath("");

        assertThat(AdminNotificationRoutes.pathWithinApplication(request)).isEqualTo("/notifications/all");
    }

    @Test
    void pathWithinApplication_shouldUseTheWholeUri_whenTheContextPathIsNotAPrefixOfIt() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/notifications/all");
        request.setServletPath("");
        request.setContextPath("/somewhere-else");

        assertThat(AdminNotificationRoutes.pathWithinApplication(request)).isEqualTo("/notifications/all");
    }

    @Test
    void aDeleteUnderAContextPath_shouldStillBeSecretProtected() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/animals/notifications/all");
        request.setServletPath("");
        request.setContextPath("/animals");

        assertThat(AdminNotificationRoutes.isSecretProtectedRoute(request)).isTrue();
    }

    @Test
    void aReplayUnderAContextPath_shouldStillBeSecretProtected() {
        MockHttpServletRequest request =
            new MockHttpServletRequest("POST", "/animals/notifications/" + REF + "/replay");
        request.setServletPath("");
        request.setContextPath("/animals");

        assertThat(AdminNotificationRoutes.isSecretProtectedRoute(request)).isTrue();
    }

    private static HttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method.trim(), path.trim());
        request.setServletPath(path.trim());
        return request;
    }
}
