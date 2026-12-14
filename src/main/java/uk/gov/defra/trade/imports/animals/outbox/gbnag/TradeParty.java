package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import java.util.List;
import uk.gov.defra.trade.imports.animals.notification.ConsignmentParty;
import uk.gov.defra.trade.imports.animals.notification.Transporter;

public record TradeParty(
    String identifier,
    String urlId,
    String name,
    CodedValue partyRoleCode,
    List<CodedValue> partyTypeCode,
    TradeAddress postalAddress,
    List<DefinedContact> definedContact
) {

    private static final String OPERATOR_ACTIVITY_TYPE =
        "https://traces-codelists.ec.europa.eu/operator_activity_type";
    private static final String UK_TRANSPORTER_AUTHORISATION =
        "https://refdata.tbc.defra.gov.uk/uk_transporter_authorisation";

    static TradeParty from(ConsignmentParty party) {
        if (party == null) {
            return null;
        }
        return new TradeParty(
            null, null, party.getName(),
            null,
            null, TradeAddress.from(party.getAddress()), definedContactFrom(party));
    }

    private static List<DefinedContact> definedContactFrom(ConsignmentParty party) {
        if (party.getEmail() == null && party.getPhone() == null) {
            return null; //NOSONAR
        }
        return List.of(new DefinedContact(null, party.getEmail(), party.getPhone()));
    }

    static TradeParty from(Transporter transporter, String referenceNumber) {
        if (transporter == null) {
            return null;
        }
        return new TradeParty(
            transporter.getApprovalNumber(),
            transporter.getApprovalNumber() != null ? UK_TRANSPORTER_AUTHORISATION : null,
            transporter.getName(),
            null,
            partyTypeCodeFrom(transporter.getType(), referenceNumber),
            TradeAddress.from(transporter.getAddress()),
            null);
    }

    @SuppressWarnings("java:S1168")
    private static List<CodedValue> partyTypeCodeFrom(String transporterType, String referenceNumber) {
        if (transporterType == null) {
            return null;
        }
        String published = CodedJourneyAnswer.publishedValue(
            "TRANSPORTER_TYPE", transporterType, operatorActivityTypeCode(transporterType), referenceNumber);
        return List.of(CodedValue.of(published, OPERATOR_ACTIVITY_TYPE));
    }

    private static String operatorActivityTypeCode(String transporterType) {
        return switch (transporterType) {
            case "Commercial" -> "COMMERCIAL_TRANSPORTER";
            case "Private" -> "PRIVATE_TRANSPORTER";
            default -> null;
        };
    }
}
