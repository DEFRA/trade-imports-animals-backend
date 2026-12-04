package uk.gov.defra.trade.imports.animals.filter;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Classifies a request as an admin notification route, and as one carrying the shared secret.
 */
public final class AdminNotificationRoutes {

    private static final String NOTIFICATIONS = "/notifications";
    private static final String REFERENCE_NUMBERS = "/notifications/reference-numbers";
    private static final String OUTBOX_EVENTS = "/notifications/[^/]+/outbox-events";
    private static final String REPLAY = "/notifications/[^/]+/replay";

    private AdminNotificationRoutes() {
    }

    public static boolean isAdminNotificationRoute(HttpServletRequest request) {
        return isSecretProtectedRoute(request)
            || isReferenceNumberListing(request)
            || isOutboxEventListing(request);
    }

    /**
     * Every {@code DELETE} under {@code /notifications}, matched by prefix, and the replay of a
     * notification's outbox events.
     */
    public static boolean isSecretProtectedRoute(HttpServletRequest request) {
        String path = pathWithinApplication(request);
        boolean isNotificationDelete =
            "DELETE".equalsIgnoreCase(request.getMethod()) && path.startsWith(NOTIFICATIONS);
        boolean isReplay = "POST".equalsIgnoreCase(request.getMethod()) && path.matches(REPLAY);
        return isNotificationDelete || isReplay;
    }

    private static boolean isReferenceNumberListing(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
            && REFERENCE_NUMBERS.equals(pathWithinApplication(request));
    }

    private static boolean isOutboxEventListing(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
            && pathWithinApplication(request).matches(OUTBOX_EVENTS);
    }

    static String pathWithinApplication(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        if (servletPath != null && !servletPath.isEmpty()) {
            return servletPath;
        }
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri != null ? uri : "";
    }
}
