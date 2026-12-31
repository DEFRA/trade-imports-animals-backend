package uk.gov.defra.trade.imports.animals.exceptions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.defra.trade.imports.animals.outbox.OutboxAggregateIds;

@WebMvcTest(GlobalExceptionHandlerWebMvcTest.FailingController.class)
@Import({GlobalExceptionHandlerWebMvcTest.FailingController.class, GlobalExceptionHandler.class})
@TestPropertySource(properties = {
    "app.base-url=http://localhost:8085",
    "outbox.sns.topic-arn=arn:aws:sns:eu-west-2:000000000000:unit-test-outbox.fifo"
})
class GlobalExceptionHandlerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void unexpectedFailure_shouldAnswerTheInternalErrorProblemCarryingTheTraceId() throws Exception {
        mockMvc.perform(get("/failing").header("x-cdp-request-id", "trace-500"))
            .andExpect(status().isInternalServerError())
            .andExpect(content().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/internal-error",
                  "title": "Internal Server Error",
                  "status": 500,
                  "detail": "An unexpected error occurred. Please try again later.",
                  "instance": "/failing",
                  "traceId": "trace-500"
                }
                """, JsonCompareMode.STRICT));
    }

    @Test
    void outboxWriteFailure_shouldAnswerTheSubmissionErrorProblemCarryingTheTraceId() throws Exception {
        mockMvc.perform(get("/failing-outbox-write").header("x-cdp-request-id", "trace-500-outbox"))
            .andExpect(status().isInternalServerError())
            .andExpect(content().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/internal-error",
                  "title": "Internal Server Error",
                  "status": 500,
                  "detail": "An error occurred during submission. Please try again.",
                  "instance": "/failing-outbox-write",
                  "traceId": "trace-500-outbox"
                }
                """, JsonCompareMode.STRICT));
    }

    @RestController
    static class FailingController {

        @GetMapping("/failing")
        String fail() {
            throw new IllegalStateException("failing on purpose");
        }

        @GetMapping("/failing-outbox-write")
        String failOutboxWrite() {
            throw new OutboxWriteException(
                "failing on purpose", OutboxAggregateIds.aggregateIdOf("GBN-AG-26-000500"), 1L,
                "trace-500-outbox");
        }
    }
}
