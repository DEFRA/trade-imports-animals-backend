package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import lombok.extern.slf4j.Slf4j;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

@Slf4j
final class CodedJourneyAnswer {

    private CodedJourneyAnswer() {
    }

    static String publishedValue(String field, String answer, String code, String referenceNumber) {
        if (code != null) {
            return code;
        }
        LogFields.withTenantMessage(
                LogFields.withReference(log.atWarn(), referenceNumber),
                NamedValuesText.of("identifier", field, "storedKey", answer))
            .log("Value sent unchanged, as its list has no code for it");
        return answer;
    }
}
