package uk.gov.defra.trade.imports.animals.notification;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** One animal-identifier unit on a {@link Species} line. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnimalIdentifier {

    private String microchip;
    private String passport;
    private String tattoo;
    private String earTag;
    private String identificationNumber;
    private String flockId;
    private String legRing;
    private String markClip;
    private String uniqueCode;
    private String classification;
    private String hatchingDate;
    private String collectionDate;
    private String productionDate;
    private String horseName;
    private String birdBreed;
    private String eggMark;
    private String identificationMark;
    private String batchNumber;
    private String identificationDetails;
    private String description;
    private ConsignmentParty permanentAddress;
}
