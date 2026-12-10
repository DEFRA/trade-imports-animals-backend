package uk.gov.defra.trade.imports.animals.notification;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Singular;

/**
 * One animal-identifier unit on a {@link Species} line.
 *
 * <p>{@code answers} holds every answer the journey asks about the animal that the event sends as a
 * coded identifier, keyed by its GBN-AG animal-identifier typeCode. The journey decides which
 * answers a commodity is asked for and which code each is sent under, so a new identifier reaches
 * the event without a change here. The horse name and the permanent address are not coded
 * identifiers: they reach the event as the animal's own name and its permanent location.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnimalIdentifier {

    @Singular(value = "answer", ignoreNullCollections = true)
    private Map<String, String> answers;

    private String horseName;
    private ConsignmentParty permanentAddress;
}
