package uk.gov.defra.trade.imports.animals.notification;

import java.math.BigDecimal;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Species {

    private String value;
    private String text;
    private String commonName;
    private Integer noOfAnimals;
    private Integer noOfPackages;
    private Integer quantity;
    private BigDecimal totalGrossWeight;
    private String earTag;
    private String passport;
    private String microchip;
    private List<AnimalIdentifier> animalIdentifiers;

}
