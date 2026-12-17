package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import lombok.extern.slf4j.Slf4j;

@Slf4j
final class CodedJourneyAnswer {

    private CodedJourneyAnswer() {
    }

    static String publishedValue(String field, String answer, String code, String referenceNumber) {
        if (code != null) {
            return code;
        }
        log.warn("Notification {} sends {} value {} unchanged, as its list has no code for it",
            referenceNumber, field, answer);
        return answer;
    }
}
