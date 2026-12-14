package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import java.util.ArrayList;
import java.util.List;
import uk.gov.defra.trade.imports.animals.notification.AnimalIdentifier;
import uk.gov.defra.trade.imports.animals.notification.Species;

public record TradeProductInstance(
    String name,
    List<Identifier> identifier,
    TradeParty permanentLocation
) {

    public TradeProductInstance {
        identifier = identifier == null ? null : List.copyOf(identifier);
    }

    static final String ANIMAL_IDENTIFIER_TYPES = "https://codelists.tbc.defra.gov.uk/animal_identifier_types";

    // The line-level identifiers Species carries for a notification with no per-animal unit.
    private static final String EAR_TAG = "EAR_TAG";
    private static final String PASSPORT = "PASSPORT";
    private static final String MICROCHIP = "MICROCHIP";

    public record Identifier(String typeCode, String content, String urlId) {}

    static List<TradeProductInstance> instancesFrom(Species species) {
        var animals = species.getAnimalIdentifiers();
        if (animals == null || animals.isEmpty()) {
            return List.of(new TradeProductInstance(null, lineIdentifiersOf(species), null));
        }
        return animals.stream()
            .map(animal -> new TradeProductInstance(
                animal.getHorseName(),
                identifiersOf(animal),
                TradeParty.from(animal.getPermanentAddress())))
            .toList();
    }

    @SuppressWarnings("java:S1168")
    private static List<Identifier> lineIdentifiersOf(Species species) {
        List<Identifier> identifiers = new ArrayList<>();
        addIfPresent(identifiers, EAR_TAG, species.getEarTag());
        addIfPresent(identifiers, PASSPORT, species.getPassport());
        addIfPresent(identifiers, MICROCHIP, species.getMicrochip());
        return identifiers.isEmpty() ? null : identifiers;
    }

    @SuppressWarnings("java:S1168")
    private static List<Identifier> identifiersOf(AnimalIdentifier animal) {
        var answers = animal.getAnswers();
        if (answers == null) {
            return null;
        }
        List<Identifier> identifiers = new ArrayList<>();
        answers.forEach((typeCode, content) -> addIfPresent(identifiers, typeCode, content));
        return identifiers.isEmpty() ? null : identifiers;
    }

    private static void addIfPresent(List<Identifier> identifiers, String typeCode, String content) {
        if (content != null && !content.isBlank()) {
            identifiers.add(new Identifier(typeCode, content, ANIMAL_IDENTIFIER_TYPES));
        }
    }
}
