package uk.gov.defra.trade.imports.animals.testsupport;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static uk.gov.defra.trade.imports.animals.notification.NotificationController.HEADER_USER_ID;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.defra.trade.imports.animals.filter.AdminSecretFilter;

public final class AdminRequests {

  public static final String ADMIN_SECRET = "test-secret";

  private AdminRequests() {}

  public static MockHttpServletRequestBuilder deleteAllNotifications(String traceIdHeader) {
    return withTraceAndUser(delete("/notifications/all"), traceIdHeader);
  }

  public static MockHttpServletRequestBuilder authorisedDeleteAllNotifications(
      String traceIdHeader) {
    return withAdminSecret(deleteAllNotifications(traceIdHeader));
  }

  public static MockHttpServletRequestBuilder replay(
      String traceIdHeader, String referenceNumber) {
    return withTraceAndUser(
        post("/notifications/{referenceNumber}/replay", referenceNumber), traceIdHeader);
  }

  public static MockHttpServletRequestBuilder authorisedReplay(
      String traceIdHeader, String referenceNumber) {
    return withAdminSecret(replay(traceIdHeader, referenceNumber));
  }

  public static MockHttpServletRequestBuilder deleteNotifications(
      String traceIdHeader, String referenceNumbersJson) {
    return withTraceAndUser(delete("/notifications"), traceIdHeader)
        .contentType(MediaType.APPLICATION_JSON)
        .content(referenceNumbersJson);
  }

  public static MockHttpServletRequestBuilder authorisedDeleteNotifications(
      String traceIdHeader, String referenceNumbersJson) {
    return withAdminSecret(deleteNotifications(traceIdHeader, referenceNumbersJson));
  }

  private static MockHttpServletRequestBuilder withTraceAndUser(
      MockHttpServletRequestBuilder request, String traceIdHeader) {
    return request.header(traceIdHeader, "trace-abc").header(HEADER_USER_ID, "user-123");
  }

  private static MockHttpServletRequestBuilder withAdminSecret(
      MockHttpServletRequestBuilder request) {
    return request.header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET);
  }
}
