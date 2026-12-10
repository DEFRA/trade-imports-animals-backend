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

    private static final String EAR_TAG = "EAR_TAG";
    private static final String PASSPORT = "PASSPORT";
    private static final String MICROCHIP = "MICROCHIP";
    private static final String TATTOO = "TATTOO";
    private static final String IDENTIFICATION_NUMBER = "IDENTIFICATION_NUMBER";
    private static final String FLOCK_ID = "FLOCK_ID";
    private static final String LEG_RING = "LEG_RING";
    private static final String MARK_CLIP = "MARK_CLIP";
    private static final String UNIQUE_CODE = "UNIQUE_CODE";
    private static final String CLASSIFICATION = "CLASSIFICATION";
    private static final String DESCRIPTION = "DESCRIPTION";
    private static final String IDENTIFICATION_DETAILS = "IDENTIFICATION_DETAILS";
    private static final String HATCHING_DATE = "HATCHING_DATE";
    private static final String COLLECTION_DATE = "COLLECTION_DATE";
    private static final String PRODUCTION_DATE = "PRODUCTION_DATE";
    private static final String BIRD_BREED = "BIRD_BREED";
    private static final String EGG_MARK = "EGG_MARK";
    private static final String IDENTIFICATION_MARK = "IDENTIFICATION_MARK";
    private static final String BATCH_NUMBER = "BATCH_NUMBER";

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
        List<Identifier> identifiers = new ArrayList<>();
        addIfPresent(identifiers, EAR_TAG, animal.getEarTag());
        addIfPresent(identifiers, PASSPORT, animal.getPassport());
        addIfPresent(identifiers, MICROCHIP, animal.getMicrochip());
        addIfPresent(identifiers, TATTOO, animal.getTattoo());
        addIfPresent(identifiers, IDENTIFICATION_NUMBER, animal.getIdentificationNumber());
        addIfPresent(identifiers, FLOCK_ID, animal.getFlockId());
        addIfPresent(identifiers, LEG_RING, animal.getLegRing());
        addIfPresent(identifiers, MARK_CLIP, animal.getMarkClip());
        addIfPresent(identifiers, UNIQUE_CODE, animal.getUniqueCode());
        addIfPresent(identifiers, CLASSIFICATION, animal.getClassification());
        addIfPresent(identifiers, BIRD_BREED, animal.getBirdBreed());
        addIfPresent(identifiers, EGG_MARK, animal.getEggMark());
        addIfPresent(identifiers, IDENTIFICATION_MARK, animal.getIdentificationMark());
        addIfPresent(identifiers, BATCH_NUMBER, animal.getBatchNumber());
        addIfPresent(identifiers, DESCRIPTION, animal.getDescription());
        addIfPresent(identifiers, IDENTIFICATION_DETAILS, animal.getIdentificationDetails());
        addIfPresent(identifiers, COLLECTION_DATE, animal.getCollectionDate());
        addIfPresent(identifiers, PRODUCTION_DATE, animal.getProductionDate());
        addIfPresent(identifiers, HATCHING_DATE, animal.getHatchingDate());
        return identifiers.isEmpty() ? null : identifiers;
    }

    private static void addIfPresent(List<Identifier> identifiers, String typeCode, String content) {
        if (content != null && !content.isBlank()) {
            identifiers.add(new Identifier(typeCode, content, ANIMAL_IDENTIFIER_TYPES));
        }
    }
}
