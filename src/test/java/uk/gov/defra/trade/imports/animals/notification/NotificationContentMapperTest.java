package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class NotificationContentMapperTest {

    private final NotificationContentMapper mapper = Mappers.getMapper(NotificationContentMapper.class);

    @Test
    void deepClone_shouldNormaliseNullCommoditiesToEmptyList() {
        Notification source = Notification.builder()
            .commodities(null)
            .build();

        Notification clone = mapper.deepClone(source);

        assertThat(clone.getCommodities()).isNotNull().isEmpty();
    }

    @Test
    void deepClone_shouldCopyEachCommodityField() {
        Species species = Species.builder()
            .value("BOV")
            .text("Bovine")
            .commonName("Domestic Cattle")
            .noOfAnimals(10)
            .noOfPackages(2)
            .quantity(5)
            .totalGrossWeight(new BigDecimal("12.5"))
            .earTag("UK123456789012")
            .passport("UK123456789")
            .microchip("900123456789012")
            .donorNameOrId("DONOR-1")
            .collectionDate(LocalDate.of(2026, 3, 1))
            .productionDate(LocalDate.of(2026, 3, 2))
            .identificationMark("MARK-1")
            .animalIdentifiers(List.of(AnimalIdentifier.builder()
                .answer("EAR_TAG", "UK123456789012")
                .horseName("Dobbin")
                .permanentAddress(consignmentParty("Owner"))
                .build()))
            .build();
        Commodity commodity = Commodity.builder()
            .name("Cow")
            .commodityCode("0102")
            .description("Live cattle")
            .totalNoOfAnimals(10)
            .totalNoOfPackages(2)
            .temperature("Ambient")
            .species(List.of(species))
            .build();
        Notification source = Notification.builder()
            .commodities(List.of(commodity))
            .build();

        Notification clone = mapper.deepClone(source);

        assertThat(clone.getCommodities()).singleElement()
            .usingRecursiveComparison()
            .isEqualTo(commodity);
    }

    @Test
    void deepClone_shouldProduceIndependentObjectGraph_soMutatingCloneDoesNotAffectSource() {
        Species sourceSpecies = Species.builder()
            .value("BOV")
            .text("Bovine")
            .build();
        Commodity complement = Commodity.builder()
            .name("Cattle")
            .species(List.of(sourceSpecies))
            .build();
        Notification source = Notification.builder()
            .commodities(List.of(complement))
            .reasonForImport("PERMANENT")
            .build();

        Notification clone = mapper.deepClone(source);
        clone.setReasonForImport("MUTATED");
        clone.getCommodities().getFirst().setName("MutatedCattle");
        clone.getCommodities().getFirst().getSpecies().getFirst().setText("MutatedBovine");

        assertThat(source.getReasonForImport()).isEqualTo("PERMANENT");
        assertThat(source.getCommodities().getFirst().getName()).isEqualTo("Cattle");
        assertThat(source.getCommodities().getFirst().getSpecies().getFirst().getText())
            .isEqualTo("Bovine");
    }

    @Test
    void deepClone_shouldRoundTripContentFields() {
        Notification source = Notification.builder()
            .origin(Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("REF-1")
                .regionOfOriginCode("GB-ENG")
                .countrySubdivisionCode("GB-NIR")
                .build())
            .commodities(List.of(Commodity.builder().name("Cattle").commodityCode("0102").build()))
            .reasonForImport("PERMANENT")
            .additionalDetails(new AdditionalDetails("HUMAN_CONSUMPTION", "true"))
            .placeOfOrigin(consignmentParty("Origin Farm"))
            .consignor(consignmentParty("Consignor Ltd"))
            .consignee(consignmentParty("Consignee Ltd"))
            .importer(consignmentParty("Importer Ltd"))
            .destination(consignmentParty("Destination Farm"))
            .cphNumber("12/345/6789")
            .transport(Transport.builder()
                .portOfEntry("GB ABD")
                .arrivalDate(LocalDate.of(2026, 12, 12))
                .meansOfTransport(MeansOfTransport.ROAD_VEHICLE)
                .transportIdentification("FR-892-LK")
                .transportDocumentReference("CMR-2026-884721")
                .transitedCountries(List.of("FR", "BE"))
                .transporter(Transporter.builder()
                    .name("Transporter Co")
                    .address(address())
                    .approvalNumber("UK/NEWCA/T1/00090953")
                    .type("Commercial")
                    .build())
                .build())
            .purposeInInternalMarket("Breeding")
            .destinationCountry("DE")
            .portOfExit("GB DVR")
            .exitDate(LocalDate.of(2026, 12, 20))
            .build();

        Notification clone = mapper.deepClone(source);

        assertThat(clone).usingRecursiveComparison().isEqualTo(source);
    }

    private static ConsignmentParty consignmentParty(String name) {
        return ConsignmentParty.builder()
            .name(name)
            .email("contact@example.com")
            .phone("01234 567890")
            .address(address())
            .build();
    }

    private static Address address() {
        return Address.builder()
            .addressLine1("1 Farm Lane")
            .addressLine2("Unit 2")
            .townOrCity("Carlisle")
            .county("Cumbria")
            .postcode("AB1 2CD")
            .countryCode("GB")
            .build();
    }
}
