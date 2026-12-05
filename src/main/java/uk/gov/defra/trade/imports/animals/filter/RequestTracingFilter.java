package uk.gov.defra.trade.imports.animals.filter;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class RequestTracingFilter implements Filter {

    public static final String TRACE_ID_HEADER_PROPERTY = "${cdp.tracing.header-name}";
    public static final String MDC_TRACE_ID = "trace.id";

    private static final String MDC_HTTP_METHOD = "http.request.method";
    public static final String MDC_URL_PATH = "url.path";
    private static final String KEY_RESPONSE_STATUS = "http.response.status_code";

    private final String traceIdHeaderName;

    public RequestTracingFilter(@Value(TRACE_ID_HEADER_PROPERTY) String traceIdHeaderName) {
        this.traceIdHeaderName = traceIdHeaderName;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        if (!(request instanceof HttpServletRequest httpRequest)) {
            chain.doFilter(request, response);
            return;
        }

        try {
            putTraceIdInMdc(httpRequest);
            MDC.put(MDC_HTTP_METHOD, httpRequest.getMethod());
            MDC.put(MDC_URL_PATH, httpRequest.getRequestURI());

            log.debug("Request received");

            chain.doFilter(request, response);

            if (response instanceof HttpServletResponse httpResponse) {
                log.atDebug()
                    .addKeyValue(KEY_RESPONSE_STATUS, httpResponse.getStatus())
                    .log("Response sent");
            }

        } finally {
            MDC.clear();
        }
    }

    private void putTraceIdInMdc(HttpServletRequest request) {
        String traceId = request.getHeader(traceIdHeaderName);
        if (traceId != null && !traceId.isBlank()) {
            MDC.put(MDC_TRACE_ID, traceId);
        }
    }
}
