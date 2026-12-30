package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedLinesOf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.AccompanyingDocument;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentType;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.ScanStatus;
import uk.gov.defra.trade.imports.animals.notification.AdditionalDetails;
import uk.gov.defra.trade.imports.animals.notification.Address;
import uk.gov.defra.trade.imports.animals.notification.AnimalIdentifier;
import uk.gov.defra.trade.imports.animals.notification.Commodity;
import uk.gov.defra.trade.imports.animals.notification.MeansOfTransport;
import uk.gov.defra.trade.imports.animals.notification.Notification;
import uk.gov.defra.trade.imports.animals.notification.NotificationAggregate;
import uk.gov.defra.trade.imports.animals.notification.ConsignmentParty;
import uk.gov.defra.trade.imports.animals.notification.Origin;
import uk.gov.defra.trade.imports.animals.notification.Species;
import uk.gov.defra.trade.imports.animals.notification.Transport;
import uk.gov.defra.trade.imports.animals.notification.Transporter;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.LoggedLine;

class GbnAgMapperTest {

    static final List<Arguments> DOCUMENT_TYPE_CODES = List.of(
        arguments(DocumentType.ITAHC, "856"),
        arguments(DocumentType.VETERINARY_HEALTH_CERTIFICATE, "853"),
        arguments(DocumentType.SELF_DECLARATION, "GBN1"),
        arguments(DocumentType.JOURNEY_LOG, "GBN3"),
        arguments(DocumentType.IMPORT_PERMIT, "911"),
        arguments(DocumentType.CITES_PERMIT_OR_CERTIFICATE, "GBN2"),
        arguments(DocumentType.AIR_WAYBILL, "740"),
        arguments(DocumentType.SEA_WAYBILL, "710"),
        arguments(DocumentType.RAIL_WAYBILL, "720"),
        arguments(DocumentType.BILL_OF_LADING, "705"),
        arguments(DocumentType.COMMERCIAL_INVOICE, "380"),
        arguments(DocumentType.PACKING_OR_SPECIES_LIST, "GBN4"),
        arguments(DocumentType.OTHER, "916"));

    private final GbnAgEventDataMapper mapper = new GbnAgEventDataMapper();

    @Nested
    class HappyPath {

        private final GbnAgEventData result = mapper.toGbnAgEventData(fullyPopulatedNotification(), 1, List.of(
            accompanyingDocument(DocumentType.ITAHC, "ITAHC-2026-0001", "2026-05-01"),
            accompanyingDocument(DocumentType.JOURNEY_LOG, "JL-778", "2026-04-20")));

        @Test
        void shouldSetConstantModelAndType() {
            assertThat(result.model()).isEqualTo("defra/certificate-internal/1");
            assertThat(result.type()).isEqualTo("gbn-ag");
        }

        @Test
        void shouldMapExchangedDocumentFields() {
            ExchangedDocument doc = result.exchangedDocument();
            assertThat(doc.identifier()).isEqualTo("GBN-AG-26-7K8M2P");
            assertThat(doc.traderAssignedId()).isEqualTo("Imports456_GB");
            assertThat(doc.notificationStatusCode()).isEqualTo("SUBMITTED");
            assertThat(doc.versionId()).isEqualTo("1");
            assertThat(doc.issueDateTime()).isEqualTo("2026-05-21T10:15:00Z");
        }

        @Test
        void shouldSendTheDocumentRevisionNumberAsAJsonString() {
            JsonNode exchangedDocument = new ObjectMapper().valueToTree(result.exchangedDocument());

            assertThat(exchangedDocument.get("versionId").isTextual()).isTrue();
            assertThat(exchangedDocument.get("versionId").textValue()).isEqualTo("1");
        }

        @Test
        void shouldSendExactlyTheExchangedDocumentKeysPimsReads() {
            JsonNode exchangedDocument = new ObjectMapper().valueToTree(result.exchangedDocument());

            assertThat(exchangedDocument.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "identifier",
                "traderAssignedId",
                "notificationStatusCode",
                "versionId",
                "issueDateTime",
                "firstSignatoryAuthentication",
                "referenceDocument");
        }

        @Test
        void shouldSendNoIssuerAnywhereInTheEventData() {
            JsonNode eventData = new ObjectMapper().valueToTree(result);

            assertThat(eventData.findValues("issuer")).isEmpty();
        }

        @Test
        void shouldMapEachAccompanyingDocumentToAReferenceDocumentInOrder() {
            assertThat(result.exchangedDocument().referenceDocument()).containsExactly(
                new ReferencedDocument(
                    "856", "https://refdata.tbc.defra.gov.uk/gbn-ag-document-types", null, "ITAHC-2026-0001", "2026-05-01"),
                new ReferencedDocument(
                    "GBN3", "https://refdata.tbc.defra.gov.uk/gbn-ag-document-types", null, "JL-778", "2026-04-20"));
        }

        @Test
        void shouldCodeEachDeclarationClauseFromItsListIncludingThePurposeInTheInternalMarket() {
            assertThat(result.exchangedDocument().firstSignatoryAuthentication().includedClause()).containsExactly(
                new Clause("PURPOSE", "INTERNAL_MARKET", "https://refdata.tbc.defra.gov.uk/gbn-ag-purposes"),
                new Clause("INTERNAL_MARKET_PURPOSE", "BREEDING",
                    "https://refdata.tbc.defra.gov.uk/gbn-ag-internal-market-purposes"),
                new Clause("GOODS_CERTIFIED_AS", "FURTHER_KEEPING",
                    "https://refdata.tbc.defra.gov.uk/gbn-ag-goods-certified-as"));
        }

        @Test
        void shouldMapConsignorAddressToTradeAddressFields() {
            TradeParty consignor = result.specifiedConsignment().consignorParty();
            assertThat(consignor.name()).isEqualTo("Astra Rosales");
            TradeAddress address = consignor.postalAddress();
            assertThat(address.lineOne()).isEqualTo("43 East Hague Extension");
            assertThat(address.lineTwo()).isEqualTo("Delectus sit odio p");
            assertThat(address.cityName()).isEqualTo("Quas occaecat ut ear");
            assertThat(address.countryId()).isEqualTo("CH");
            assertThat(address.postcodeCode()).isEqualTo("2051");
            assertThat(address.countrySubDivisionName()).isEqualTo("Soleure");
            assertThat(address.countryName()).isNull();
            assertThat(consignor.definedContact()).isNull();
        }

        @Test
        void shouldMapDestinationToDeliveryPartyAndPlaceOfOriginToDespatchParty() {
            assertThat(result.specifiedConsignment().deliveryParty().name()).isEqualTo("Linus George Ltd");
            TradeParty despatch = result.specifiedConsignment().despatchParty();
            assertThat(despatch.name()).isEqualTo("Granja del Valle de Tenerife");
            assertThat(despatch.partyRoleCode()).isNull();
            assertThat(despatch.identifier()).isNull();
        }

        @Test
        void shouldMapConsigneeAndImporterParties() {
            TradeParty consignee = result.specifiedConsignment().consigneeParty();
            assertThat(consignee.name()).isEqualTo("Linus George Ltd");
            assertThat(consignee.postalAddress().lineOne()).isEqualTo("558 Oak Street");
            assertThat(consignee.postalAddress().countryId()).isEqualTo("CH");

            TradeParty importer = result.specifiedConsignment().importer();
            assertThat(importer.name()).isEqualTo("GB Animal Imports");
            assertThat(importer.postalAddress().lineOne()).isEqualTo("5 Port Way");
            assertThat(importer.postalAddress().countryId()).isEqualTo("GB");
        }

        @Test
        void shouldMapCarrierFromTransporter() {
            TradeParty carrier = result.specifiedConsignment().carrier();
            assertThat(carrier.name()).isEqualTo("Acme Transport Ltd");
            assertThat(carrier.partyRoleCode()).isNull();
            assertThat(carrier.identifier()).isEqualTo("UK-TR-123456");
            assertThat(carrier.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/uk_transporter_authorisation");
            assertThat(carrier.partyTypeCode()).singleElement().satisfies(code -> {
                assertThat(code.value()).isEqualTo("COMMERCIAL_TRANSPORTER");
                assertThat(code.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/gbn-ag-transporter-types");
            });
        }

        @Test
        void shouldMapCountrySubdivisionToTheSubdivisionOfOriginEntry() {
            TradeCountry originCountry = result.specifiedConsignment().originCountry();
            assertThat(originCountry.code().value()).isEqualTo("ES");
            assertThat(originCountry.subordinateTradeCountrySubDivision()).singleElement().satisfies(subdivision -> {
                assertThat(subdivision.identifier()).isEqualTo("ES-CN");
                assertThat(subdivision.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/country_subdivisions");
                assertThat(subdivision.functionTypeCode().content()).isEqualTo("106");
            });
        }

        @Test
        void shouldMapRegionOfOriginCodeToItsOwnField() {
            assertThat(result.specifiedConsignment().originCountry().regionOfOriginCode()).isEqualTo("ES-12345");
        }

        @Test
        void shouldMapCphNumberToFinalDestinationLocation() {
            LogisticsLocation destination = result.specifiedConsignment().finalDestinationLocation();
            assertThat(destination.identifier()).isEqualTo("CPH19876");
            assertThat(destination.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/cph_number");
            assertThat(destination.name()).isNull();
            assertThat(destination.postalAddress()).isNull();
        }

        @Test
        void shouldMapTransitedCountriesToTransitTradeCountry() {
            assertThat(result.specifiedConsignment().transitTradeCountry()).satisfiesExactly(
                belgium -> assertThat(belgium.code().value()).isEqualTo("BE"),
                germany -> assertThat(germany.code().value()).isEqualTo("DE"));
        }

        @Test
        void shouldMapTransportDocumentReferenceWithTypeInferredFromMeansOfTransportAndCodedFromTheDocumentTypeCodelist() {
            LogisticsTransportMovement movement =
                result.specifiedConsignment().mainCarriageLogisticsTransportMovement().getFirst();
            assertThat(movement.transportContractRelatedReferencedDocument()).singleElement().satisfies(doc -> {
                assertThat(doc.identifier()).isEqualTo("CMR-2026-884721");
                assertThat(doc.typeCode()).isEqualTo("730");
                assertThat(doc.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/gbn-ag-document-types");
                assertThat(doc.relationshipTypeCode()).isNull();
                assertThat(doc.issueDateTime()).isNull();
            });
        }

        @Test
        void shouldMapPortOfEntryToUnloadingBaseport() {
            LogisticsLocation port = result.specifiedConsignment().unloadingBaseportLocation();
            assertThat(port.identifier()).isEqualTo("GBDVR");
            assertThat(port.urlId()).isNull();
        }

        @Test
        void shouldMapTransportMovementWithIntegerModeCodeAndArrivalEvent() {
            LogisticsTransportMovement movement =
                result.specifiedConsignment().mainCarriageLogisticsTransportMovement().getFirst();
            assertThat(movement.modeCode()).isEqualTo(3);
            assertThat(movement.usedLogisticsTransportMeans().name()).isEqualTo("AB-1234");
            TransportEvent arrival = movement.arrivalEvent().getFirst();
            assertThat(arrival.scheduledOccurrenceDateTime()).isEqualTo("2026-05-06T00:00:00Z");
            assertThat(arrival.occurrenceLogisticsLocation()).isNull();
        }

        @Test
        void shouldConvertUnweanedAnimalsStringToBoolean() {
            assertThat(result.specifiedConsignment().isOrHasUnweanedAnimals()).isTrue();
        }

        @Test
        void shouldMapCommodityToSingleConsignmentItemWithTradeLine() {
            List<ConsignmentItem> items = result.specifiedConsignment().includedConsignmentItem();
            assertThat(items).hasSize(1);
            TradeLineItem line = items.getFirst().includedTradeLineItem().getFirst();

            assertThat(line.description()).containsExactly("Live bovine animals");
            assertThat(line.commonName()).isEqualTo("Domestic cattle");
            assertThat(line.scientificName()).isEqualTo("Bos taurus");
            assertThat(line.applicableClassification()).singleElement().satisfies(c -> {
                assertThat(c.systemId()).isEqualTo("CN");
                assertThat(c.classCode().value()).isEqualTo("01020000");
                assertThat(c.classCode().urlId()).isNull();
            });
            assertThat(line.specifiedLineTradeDelivery().getFirst().productUnitQuantity())
                .satisfies(q -> {
                    assertThat(q.content()).isEqualTo(20L);
                    assertThat(q.unitCode()).isNull();
                });
            assertThat(line.physicalReferencedLogisticsPackage().getFirst().itemQuantity()).isEqualTo(1);
        }

        @Test
        void shouldReshapeEachAnimalsEarTagAndPassportIntoItsOwnProductInstance() {
            TradeLineItem line = result.specifiedConsignment()
                .includedConsignmentItem().getFirst().includedTradeLineItem().getFirst();
            List<TradeProductInstance> instances = line.individualTradeProductInstance();
            assertThat(instances).hasSize(2);
            assertThat(instances.getFirst().identifier()).satisfiesExactly(
                earTag -> {
                    assertThat(earTag.typeCode()).isEqualTo("EAR_TAG");
                    assertThat(earTag.content()).isEqualTo("UK01234567890");
                },
                passport -> {
                    assertThat(passport.typeCode()).isEqualTo("PASSPORT");
                    assertThat(passport.content()).isEqualTo("UK0123456700999");
                });
            assertThat(instances.getLast().identifier()).satisfiesExactly(
                earTag -> {
                    assertThat(earTag.typeCode()).isEqualTo("EAR_TAG");
                    assertThat(earTag.content()).isEqualTo("UK01234567891");
                },
                passport -> {
                    assertThat(passport.typeCode()).isEqualTo("PASSPORT");
                    assertThat(passport.content()).isEqualTo("UK0123456700998");
                });
            assertThat(instances.getFirst().name()).isNull();
            assertThat(instances.getFirst().permanentLocation()).isNull();
        }

        @Test
        void shouldNameTheIdentifierTypeListOnEveryAnimalIdentifier() {
            TradeLineItem line = result.specifiedConsignment()
                .includedConsignmentItem().getFirst().includedTradeLineItem().getFirst();
            assertThat(line.individualTradeProductInstance())
                .flatExtracting(TradeProductInstance::identifier)
                .hasSize(4)
                .extracting(TradeProductInstance.Identifier::urlId)
                .containsOnly("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
        }
    }

    @Nested
    class MinimalAndDefaults {

        private final GbnAgEventData result = mapper.toGbnAgEventData(
            NotificationAggregate.builder()
                .referenceNumber("GBN-AG-26-MIN001")
                .status(NotificationStatus.DRAFT)
                .notification(Notification.builder().build())
                .build(), null, List.of());

        @Test
        void shouldStillSetConstantsAndIdentifier() {
            assertThat(result.model()).isEqualTo("defra/certificate-internal/1");
            assertThat(result.type()).isEqualTo("gbn-ag");
            assertThat(result.exchangedDocument().identifier()).isEqualTo("GBN-AG-26-MIN001");
            assertThat(result.exchangedDocument().notificationStatusCode()).isEqualTo("DRAFT");
            assertThat(result.exchangedDocument().versionId()).isNull();
        }

        @Test
        void shouldMapAbsentDomainFieldsToNullWithoutError() {
            ExchangedDocument doc = result.exchangedDocument();
            assertThat(doc.traderAssignedId()).isNull();
            assertThat(doc.issueDateTime()).isNull();
            assertThat(doc.referenceDocument()).isNull();

            SpecifiedConsignment consignment = result.specifiedConsignment();
            assertThat(consignment.consignorParty()).isNull();
            assertThat(consignment.consigneeParty()).isNull();
            assertThat(consignment.deliveryParty()).isNull();
            assertThat(consignment.despatchParty()).isNull();
            assertThat(consignment.importer()).isNull();
            assertThat(consignment.carrier()).isNull();
            assertThat(consignment.originCountry()).isNull();
            assertThat(consignment.unloadingBaseportLocation()).isNull();
            assertThat(consignment.finalDestinationLocation()).isNull();
            assertThat(consignment.mainCarriageLogisticsTransportMovement()).isNull();
            assertThat(consignment.transitTradeCountry()).isNull();
            assertThat(consignment.isOrHasUnweanedAnimals()).isNull();
            assertThat(consignment.includedConsignmentItem()).isNull();
        }

        @Test
        void shouldEmitTwoRequiredClausesWithNoContentOrListUrl_whenNothingIsAnswered() {
            assertThat(result.exchangedDocument().firstSignatoryAuthentication().includedClause()).containsExactly(
                new Clause("PURPOSE", null, null),
                new Clause("GOODS_CERTIFIED_AS", null, null));
        }
    }

    @Test
    void toGbnAgEventData_shouldReturnNull_whenNotificationNull() {
        assertThat(mapper.toGbnAgEventData(null, null, List.of())).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "internalMarket,INTERNAL_MARKET",
        "transhipmentOrOnwardTravel,TRANSHIPMENT_OR_ONWARD_TRAVEL",
        "transit,TRANSIT",
        "reEntry,RE_ENTRY",
        "temporaryAdmissionHorses,TEMPORARY_ADMISSION"
    })
    void shouldSendEachReasonForImportAsItsPurposeCode(String reasonForImport, String code) {
        List<Clause> clauses = clausesOf(Notification.builder().reasonForImport(reasonForImport).build());

        assertThat(clauses.getFirst())
            .isEqualTo(new Clause("PURPOSE", code, "https://refdata.tbc.defra.gov.uk/gbn-ag-purposes"));
    }

    @ParameterizedTest
    @CsvSource({
        "transfer-of-ownership-sale-gift,TRANSFER_OF_OWNERSHIP_SALE_GIFT",
        "transfer-of-ownership-rescue,TRANSFER_OF_OWNERSHIP_RESCUE",
        "breeding,BREEDING",
        "research,RESEARCH",
        "racing-competition-show-or-training,RACING_COMPETITION_SHOW_OR_TRAINING",
        "approved-premises-or-body,APPROVED_PREMISES_OR_BODY",
        "companion-animal-not-for-resale-or-rehoming,COMPANION_ANIMAL_NOT_FOR_RESALE_OR_REHOMING",
        "production,PRODUCTION",
        "slaughter,SLAUGHTER",
        "fattening,FATTENING",
        "restocking,RESTOCKING"
    })
    void shouldSendEachPurposeInTheInternalMarketAsItsCode(String purposeInInternalMarket, String code) {
        List<Clause> clauses = clausesOf(Notification.builder()
            .reasonForImport("internalMarket").purposeInInternalMarket(purposeInInternalMarket).build());

        assertThat(clauses.get(1)).isEqualTo(new Clause(
            "INTERNAL_MARKET_PURPOSE", code, "https://refdata.tbc.defra.gov.uk/gbn-ag-internal-market-purposes"));
    }

    @ParameterizedTest
    @CsvSource({
        "further-keeping,FURTHER_KEEPING",
        "slaughter,SLAUGHTER",
        "confined-establishment,CONFINED_ESTABLISHMENT",
        "germinal-products,GERMINAL_PRODUCTS",
        "registered-equine-animal,REGISTERED_EQUIDAE",
        "travelling-circus-animal-act,TRAVELLING_CIRCUS_ANIMAL_ACT",
        "exhibition,EXHIBITION",
        "event-or-activity-near-borders,EVENT_OR_ACTIVITY_NEAR_BORDERS",
        "release-into-the-wild,RELEASE_INTO_THE_WILD",
        "dispatch-centre,DISPATCH_CENTRE",
        "relaying-area-purification-centre,RELAYING_AREA_PURIFICATION_CENTRE",
        "ornamental-aquaculture-establishment,ORNAMENTAL_AQUACULTURE_ESTABLISHMENT",
        "technical-use,TECHNICAL_USE",
        "quarantine-or-similar-establishment,QUARANTINE_OR_SIMILAR_ESTABLISHMENT",
        "live-aquatic-animals-for-human-consumption,LIVE_AQUATIC_ANIMALS_FOR_HUMAN_CONSUMPTION",
        "other,OTHER"
    })
    void shouldSendEachCertifiedAsAnswerAsItsGoodsCertifiedAsCode(String certifiedFor, String code) {
        List<Clause> clauses = clausesOf(Notification.builder()
            .additionalDetails(new AdditionalDetails(certifiedFor, null)).build());

        assertThat(clauses.getLast()).isEqualTo(new Clause(
            "GOODS_CERTIFIED_AS", code, "https://refdata.tbc.defra.gov.uk/gbn-ag-goods-certified-as"));
    }

    @Test
    void shouldSendAStoredValueUnchangedWithItsListUrl_whenItsListHasNoCodeForIt() {
        Notification notification = Notification.builder()
            .reasonForImport("internalMarket")
            .purposeInInternalMarket("display")
            .additionalDetails(new AdditionalDetails("circus-retirement", null))
            .build();
        List<Clause> clauses = new ArrayList<>();

        List<ILoggingEvent> logged =
            loggedBy(CodedJourneyAnswer.class, () -> clauses.addAll(clausesOf(notification)));

        String message = "Value sent unchanged, as its list has no code for it";
        assertThat(loggedLinesOf(logged)).containsExactly(
            new LoggedLine(Level.WARN, message, Map.of(
                "event.reference", "GBN-AG-26-CLS001",
                "tenant.message", "identifier INTERNAL_MARKET_PURPOSE, storedKey display")),
            new LoggedLine(Level.WARN, message, Map.of(
                "event.reference", "GBN-AG-26-CLS001",
                "tenant.message", "identifier GOODS_CERTIFIED_AS, storedKey circus-retirement")));
        assertThat(clauses).containsExactly(
            new Clause("PURPOSE", "INTERNAL_MARKET", "https://refdata.tbc.defra.gov.uk/gbn-ag-purposes"),
            new Clause("INTERNAL_MARKET_PURPOSE", "display",
                "https://refdata.tbc.defra.gov.uk/gbn-ag-internal-market-purposes"),
            new Clause("GOODS_CERTIFIED_AS", "circus-retirement",
                "https://refdata.tbc.defra.gov.uk/gbn-ag-goods-certified-as"));
    }

    @Test
    void shouldLeaveOutTheInternalMarketPurposeClause_whenTheReasonIsNotInternalMarket() {
        List<Clause> clauses = clausesOf(Notification.builder()
            .reasonForImport("transit").purposeInInternalMarket("breeding").build());

        assertThat(clauses).extracting(Clause::identifier).containsExactly("PURPOSE", "GOODS_CERTIFIED_AS");
    }

    private List<Clause> clausesOf(Notification notification) {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-CLS001")
            .notification(notification)
            .build();
        return mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .exchangedDocument().firstSignatoryAuthentication().includedClause();
    }

    @ParameterizedTest
    @CsvSource({
        "Commercial,COMMERCIAL_TRANSPORTER",
        "Private,PRIVATE_TRANSPORTER"
    })
    void shouldSendEachTransporterTypeAsItsOperatorActivityTypeCode(String transporterType, String code) {
        TradeParty carrier = carrierOf(transporterType);

        assertThat(carrier.partyTypeCode()).containsExactly(
            CodedValue.of(code, "https://refdata.tbc.defra.gov.uk/gbn-ag-transporter-types"));
    }

    @Test
    void shouldSendATransporterTypeUnchangedWithItsListUrl_whenItsListHasNoCodeForIt() {
        TradeParty carrier = carrierOf("Chartered");

        assertThat(carrier.partyTypeCode()).containsExactly(
            CodedValue.of("Chartered", "https://refdata.tbc.defra.gov.uk/gbn-ag-transporter-types"));
    }

    @Test
    void shouldLeaveOutThePartyTypeCode_whenTheTransporterHasNoType() {
        TradeParty carrier = carrierOf(null);

        assertThat(carrier.partyTypeCode()).isNull();
    }

    private TradeParty carrierOf(String transporterType) {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-TRP001")
            .notification(Notification.builder()
                .transport(Transport.builder()
                    .transporter(Transporter.builder().name("Acme Transport Ltd").type(transporterType).build())
                    .build())
                .build())
            .build();
        return mapper.toGbnAgEventData(notificationAggregate, 1, List.of()).specifiedConsignment().carrier();
    }

    @ParameterizedTest
    @FieldSource("DOCUMENT_TYPE_CODES")
    void shouldCodeEachDocumentTypeFromTheDocumentTypeCodelist(DocumentType type, String typeCode) {
        ReferencedDocument document = mapper.toGbnAgEventData(
                fullyPopulatedNotification(), 1, List.of(accompanyingDocument(type, "REF-1", "2026-05-01")))
            .exchangedDocument().referenceDocument().getFirst();

        assertThat(document.typeCode()).isEqualTo(typeCode);
        assertThat(document.urlId()).isEqualTo("https://refdata.tbc.defra.gov.uk/gbn-ag-document-types");
    }

    @Test
    void shouldCodeEveryDocumentTypeTheEnumHolds() {
        assertThat(DocumentType.values()).hasSize(DOCUMENT_TYPE_CODES.size());
    }

    @Test
    void shouldLeaveIssueDateOut_whenDocumentHasNoDateOfIssue() {
        AccompanyingDocument undated = AccompanyingDocument.builder()
            .documentType(DocumentType.OTHER).documentReference("REF-2").build();

        ReferencedDocument document = mapper.toGbnAgEventData(fullyPopulatedNotification(), 1, List.of(undated))
            .exchangedDocument().referenceDocument().getFirst();

        assertThat(document.issueDateTime()).isNull();
    }

    @Test
    void shouldEmitIssueDateTimeWithItsSubMillisecondDigitsIntact() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-NANO01")
            .status(NotificationStatus.SUBMITTED)
            .updated(Instant.parse("2026-05-21T10:15:00.123456789Z"))
            .notification(Notification.builder().build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of()).exchangedDocument().issueDateTime())
            .isEqualTo("2026-05-21T10:15:00.123456789Z");
    }

    @Test
    void shouldEmitArrivalDateAsUtcMidnight_whateverTheJvmDefaultZone() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-ARV001")
            .notification(Notification.builder()
                .transport(Transport.builder()
                    .arrivalDate(LocalDate.parse("2026-07-21"))
                    .build())
                .build())
            .build();

        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"));
        try {
            TransportEvent arrival = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().mainCarriageLogisticsTransportMovement().getFirst()
            .arrivalEvent().getFirst();

            assertThat(arrival.scheduledOccurrenceDateTime()).isEqualTo("2026-07-21T00:00:00Z");
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @ParameterizedTest
    @CsvSource({"VESSEL,1", "RAILWAY,2", "ROAD_VEHICLE,3", "AIRPLANE,4"})
    void shouldMapMeansOfTransportToUnRec19ModeCode(MeansOfTransport means, int expectedCode) {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-MODE01")
            .notification(Notification.builder()
                .transport(Transport.builder().meansOfTransport(means).build())
                .build())
            .build();

        Integer modeCode = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().mainCarriageLogisticsTransportMovement().getFirst().modeCode();

        assertThat(modeCode).isEqualTo(expectedCode);
    }

    @Test
    void shouldMapLogisticsPackageToNull_whenTotalNoOfPackagesNull() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-PKG001")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .totalNoOfPackages(null)
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.physicalReferencedLogisticsPackage()).isNull();
    }

    @Test
    void shouldMapIndividualTradeProductInstanceToNull_whenSpeciesAbsent() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SPC001")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.individualTradeProductInstance()).isNull();
        assertThat(line.scientificName()).isNull();
    }

    @Test
    void shouldMapApplicableClassificationToNull_whenCommodityCodeAbsent() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-CN001")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.applicableClassification()).isNull();
    }

    @Test
    void shouldMapScientificNameToNull_whenSpeciesEmpty() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SPC004")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .species(List.of())
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.scientificName()).isNull();
    }

    @Test
    void shouldMapDescriptionOntoTheComplementTotalsLine_whenSpeciesEmpty() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SPC005")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .commodityCode("01020000")
                        .description("Live bovine animals")
                        .species(List.of())
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.description()).containsExactly("Live bovine animals");
        assertThat(line.commonName()).isNull();
        assertThat(line.scientificName()).isNull();
    }

    @Test
    void shouldMapCommodityNameOntoTheComplementTotalsLine_whenSpeciesEmpty() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SPC006")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .name("Cow")
                        .commodityCode("0102")
                        .description("Live bovine animals")
                        .species(List.of())
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.commonName()).isEqualTo("Cow");
    }

    @Test
    void shouldMapIncludedConsignmentItemToNull_whenCommoditiesEmpty() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-EMPTY")
            .notification(Notification.builder()
                .commodities(List.of())
                .build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem()).isNull();
    }

    @Test
    void shouldOmitBlankCommonNameDescriptionAndClassification() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-BLANK")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .commodityCode("   ")
                        .description("   ")
                        .species(List.of(Species.builder()
                            .value("1148346")
                            .text("Bos taurus")
                            .commonName("   ")
                            .build()))
                        .build()))
                .build())
            .build();

        TradeLineItem line = firstLineOf(notificationAggregate);

        assertThat(line.applicableClassification()).isNull();
        assertThat(line.description()).isNull();
        assertThat(line.commonName()).isNull();
    }

    @Test
    void shouldMapCommonNameToNull_whenCommodityNameAbsent() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-CMD001")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .build()))
                .build())
            .build();

        TradeLineItem line = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();

        assertThat(line.commonName()).isNull();
        assertThat(line.description()).isNull();
    }

    @Test
    void shouldMapEachSpeciesToItsOwnTradeLineWithItsOwnCounts() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SCI001")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .commodityCode("0102")
                        .totalNoOfAnimals(15L)
                        .totalNoOfPackages(3)
                        .species(List.of(
                            Species.builder().value("1148346").text("Bos taurus")
                                .noOfAnimals(12L).noOfPackages(1).build(),
                            Species.builder().value("749313").text("Bubalus bubalis")
                                .noOfAnimals(3L).noOfPackages(2).build()))
                        .build()))
                .build())
            .build();

        List<TradeLineItem> lines = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst().includedTradeLineItem();

        assertThat(lines).satisfiesExactly(
            cattle -> {
                assertThat(cattle.scientificName()).isEqualTo("Bos taurus");
                assertThat(cattle.specifiedLineTradeDelivery().getFirst().productUnitQuantity().content()).isEqualTo(12L);
                assertThat(cattle.physicalReferencedLogisticsPackage().getFirst().itemQuantity()).isEqualTo(1);
            },
            buffalo -> {
                assertThat(buffalo.scientificName()).isEqualTo("Bubalus bubalis");
                assertThat(buffalo.specifiedLineTradeDelivery().getFirst().productUnitQuantity().content()).isEqualTo(3L);
                assertThat(buffalo.physicalReferencedLogisticsPackage().getFirst().itemQuantity()).isEqualTo(2);
            });
        assertThat(lines).isNotEmpty().allSatisfy(line -> {
            assertThat(line.applicableClassification()).singleElement()
                .satisfies(c -> assertThat(c.classCode().value()).isEqualTo("0102"));
            assertThat(line.commonName()).isNull();
            assertThat(line.description()).isNull();
        });
    }

    @Test
    void shouldPublishATradeLineQuantityAboveTheLargestInteger() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-BIGCNT")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                    .commodityCode("0102")
                    .species(List.of(Species.builder()
                        .value("1148346").text("Bos taurus").noOfAnimals(3_000_000_000L).build()))
                    .build()))
                .build())
            .build();

        assertThat(firstLineOf(notificationAggregate).specifiedLineTradeDelivery().getFirst()
            .productUnitQuantity().content()).isEqualTo(3_000_000_000L);
    }

    @Test
    void shouldMapHorseNameAndIdentifiersForEachHorse() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-HRS001",
            Species.builder().value("822332").text("Equus caballus")
                .animalIdentifiers(List.of(
                    AnimalIdentifier.builder()
                        .answer("MICROCHIP", "826003200123456").answer("PASSPORT", "GBR-826-0012345").horseName("Starlight").build(),
                    AnimalIdentifier.builder()
                        .answer("MICROCHIP", "826003200654321").answer("PASSPORT", "GBR-826-0054321").horseName("Moonbeam").build()))
                .build());

        TradeLineItem line = firstLineOf(notificationAggregate);

        assertThat(line.scientificName()).isEqualTo("Equus caballus");
        assertThat(line.individualTradeProductInstance()).satisfiesExactly(
            starlight -> {
                assertThat(starlight.name()).isEqualTo("Starlight");
                assertThat(starlight.identifier()).satisfiesExactly(
                    microchip -> {
                        assertThat(microchip.typeCode()).isEqualTo("MICROCHIP");
                        assertThat(microchip.content()).isEqualTo("826003200123456");
                    },
                    passport -> {
                        assertThat(passport.typeCode()).isEqualTo("PASSPORT");
                        assertThat(passport.content()).isEqualTo("GBR-826-0012345");
                    });
            },
            moonbeam -> {
                assertThat(moonbeam.name()).isEqualTo("Moonbeam");
                assertThat(moonbeam.identifier()).satisfiesExactly(
                    microchip -> {
                        assertThat(microchip.typeCode()).isEqualTo("MICROCHIP");
                        assertThat(microchip.content()).isEqualTo("826003200654321");
                    },
                    passport -> {
                        assertThat(passport.typeCode()).isEqualTo("PASSPORT");
                        assertThat(passport.content()).isEqualTo("GBR-826-0054321");
                    });
            });
    }

    @Test
    void shouldMapTattooAndPermanentAddressForEachDog() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-DOG001",
            Species.builder().value("923502").text("Canis lupus familiaris")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("MICROCHIP", "900123456789012")
                    .answer("TATTOO", "TT-4471")
                    .permanentAddress(ConsignmentParty.builder()
                        .name("Brighton home")
                        .phone("01273 555017")
                        .email("owner@example.co.uk")
                        .address(Address.builder()
                            .addressLine1("182 Ditchling Road")
                            .townOrCity("Brighton")
                            .postcode("BN1 7JE")
                            .countryCode("GB")
                            .build())
                        .build())
                    .build()))
                .build());

        TradeLineItem line = firstLineOf(notificationAggregate);
        TradeProductInstance dog = line.individualTradeProductInstance().getFirst();

        assertThat(line.scientificName()).isEqualTo("Canis lupus familiaris");
        assertThat(dog.name()).isNull();
        assertThat(dog.identifier()).satisfiesExactly(
            microchip -> {
                assertThat(microchip.typeCode()).isEqualTo("MICROCHIP");
                assertThat(microchip.content()).isEqualTo("900123456789012");
            },
            tattoo -> {
                assertThat(tattoo.typeCode()).isEqualTo("TATTOO");
                assertThat(tattoo.content()).isEqualTo("TT-4471");
            });
        assertThat(dog.permanentLocation()).satisfies(home -> {
            assertThat(home.name()).isEqualTo("Brighton home");
            assertThat(home.postalAddress().lineOne()).isEqualTo("182 Ditchling Road");
            assertThat(home.postalAddress().cityName()).isEqualTo("Brighton");
            assertThat(home.postalAddress().postcodeCode()).isEqualTo("BN1 7JE");
            assertThat(home.definedContact()).singleElement().satisfies(contact -> {
                assertThat(contact.telephoneUniversalCommunication()).isEqualTo("01273 555017");
                assertThat(contact.emailURIUniversalCommunication()).isEqualTo("owner@example.co.uk");
            });
        });
    }

    @Test
    void shouldCarryEveryTypedIdentifierOntoTheAnimalsIdentifierList() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-RAT001",
            Species.builder().value("1234").text("Struthio camelus")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("EAR_TAG", "UK01234567890")
                    .answer("PASSPORT", "UK0123456700999")
                    .answer("MICROCHIP", "826003200654321")
                    .answer("TATTOO", "TT-4471")
                    .answer("IDENTIFICATION_NUMBER", "ID-0001")
                    .answer("FLOCK_ID", "FLOCK-2026-001")
                    .answer("LEG_RING", "GB2026-001234")
                    .answer("MARK_CLIP", "CLIP-7")
                    .answer("UNIQUE_CODE", "UNIQ-9")
                    .build()))
                .build());

        TradeProductInstance animal = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(animal.identifier())
            .extracting(TradeProductInstance.Identifier::typeCode, TradeProductInstance.Identifier::content)
            .containsExactly(
                tuple("EAR_TAG", "UK01234567890"),
                tuple("PASSPORT", "UK0123456700999"),
                tuple("MICROCHIP", "826003200654321"),
                tuple("TATTOO", "TT-4471"),
                tuple("IDENTIFICATION_NUMBER", "ID-0001"),
                tuple("FLOCK_ID", "FLOCK-2026-001"),
                tuple("LEG_RING", "GB2026-001234"),
                tuple("MARK_CLIP", "CLIP-7"),
                tuple("UNIQUE_CODE", "UNIQ-9"));
        assertThat(animal.identifier())
            .extracting(TradeProductInstance.Identifier::urlId)
            .containsOnly("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
    }

    @Test
    void shouldCarryAHorseNameAsTheAnimalsNameRatherThanAnIdentifierEntry() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-HRS001",
            Species.builder().value("9012").text("Equus cabalus")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("PASSPORT", "UK0123456700999")
                    .answer("MICROCHIP", "826003200654321")
                    .horseName("Silver")
                    .build()))
                .build());

        TradeProductInstance horse = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(horse.name()).isEqualTo("Silver");
        assertThat(horse.identifier())
            .extracting(TradeProductInstance.Identifier::typeCode, TradeProductInstance.Identifier::content)
            .containsExactly(
                tuple("PASSPORT", "UK0123456700999"),
                tuple("MICROCHIP", "826003200654321"));
    }

    @Test
    void shouldCarryAHatchingEggsClassificationMarksBatchAndThreeDatesOntoTheIdentifierList() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-EGG001",
            Species.builder().value("3456").text("Phasianidae")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("CLASSIFICATION", "FERTILIZED_EGGS")
                    .answer("EGG_MARK", "EGG-2026-001")
                    .answer("IDENTIFICATION_MARK", "MARK-2026-001")
                    .answer("BATCH_NUMBER", "BATCH-2026-001")
                    .answer("DESCRIPTION", "Brown shelled")
                    .answer("COLLECTION_DATE", "2026-03-01")
                    .answer("PRODUCTION_DATE", "2026-03-02")
                    .answer("HATCHING_DATE", "2026-03-27")
                    .build()))
                .build());

        TradeProductInstance eggs = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(eggs.identifier())
            .extracting(TradeProductInstance.Identifier::typeCode, TradeProductInstance.Identifier::content)
            .containsExactly(
                tuple("CLASSIFICATION", "FERTILIZED_EGGS"),
                tuple("EGG_MARK", "EGG-2026-001"),
                tuple("IDENTIFICATION_MARK", "MARK-2026-001"),
                tuple("BATCH_NUMBER", "BATCH-2026-001"),
                tuple("DESCRIPTION", "Brown shelled"),
                tuple("COLLECTION_DATE", "2026-03-01"),
                tuple("PRODUCTION_DATE", "2026-03-02"),
                tuple("HATCHING_DATE", "2026-03-27"));
        assertThat(eggs.identifier())
            .extracting(TradeProductInstance.Identifier::urlId)
            .containsOnly("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
    }

    @Test
    void shouldCarryAParrotsDescriptionOntoTheIdentifierList() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-PAR001",
            Species.builder().value("7890").text("Psittaciformes")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("MICROCHIP", "826003200654321")
                    .answer("LEG_RING", "GB2026-001234")
                    .answer("DESCRIPTION", "African grey with red tail feathers")
                    .build()))
                .build());

        TradeProductInstance parrot = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(parrot.identifier())
            .extracting(TradeProductInstance.Identifier::typeCode, TradeProductInstance.Identifier::content)
            .containsExactly(
                tuple("MICROCHIP", "826003200654321"),
                tuple("LEG_RING", "GB2026-001234"),
                tuple("DESCRIPTION", "African grey with red tail feathers"));
    }

    @Test
    void shouldCarryNoIdentifierListForAnAnimalTheJourneySendsNoAnswersFor() {
        AnimalIdentifier horseOnly = new AnimalIdentifier();
        horseOnly.setHorseName("Starlight");
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-NUL001",
            Species.builder().value("9012").text("Equus cabalus")
                .animalIdentifiers(List.of(horseOnly))
                .build());

        TradeProductInstance horse = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(horse.name()).isEqualTo("Starlight");
        assertThat(horse.identifier()).isNull();
    }

    @Test
    void shouldSendAnyAnswerCodeTheJourneyGivesIt_soANewIdentifierNeedsNoChangeHere() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-NEW001",
            Species.builder().value("1234").text("Serpentes")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("A_CODE_THIS_SERVICE_HAS_NEVER_HEARD_OF", "VALUE-1")
                    .build()))
                .build());

        TradeProductInstance animal = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(animal.identifier()).singleElement().satisfies(entry -> {
            assertThat(entry.typeCode()).isEqualTo("A_CODE_THIS_SERVICE_HAS_NEVER_HEARD_OF");
            assertThat(entry.content()).isEqualTo("VALUE-1");
            assertThat(entry.urlId()).isEqualTo("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
        });
    }

    @Test
    void shouldCarryNoIdentifierListForAnAnimalHoldingNoAnswer() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-EMP001",
            Species.builder().value("1234").text("Serpentes")
                .animalIdentifiers(List.of(AnimalIdentifier.builder().build()))
                .build());

        TradeProductInstance animal = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(animal.identifier()).isNull();
    }

    @Test
    void shouldCarryTheClassificationAdditionalDetailsAndHatchingDateOntoTheAnimalsIdentifierList() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-CHK001",
            Species.builder().value("5678").text("Gallus gallus")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("FLOCK_ID", "FLOCK-2026-001")
                    .answer("CLASSIFICATION", "LAYING_PULLETS")
                    .answer("DESCRIPTION", "Brown feathered")
                    .answer("IDENTIFICATION_DETAILS", "Hatchery batch 12")
                    .answer("HATCHING_DATE", "2026-03-27")
                    .build()))
                .build());

        TradeProductInstance chick = firstLineOf(notificationAggregate).individualTradeProductInstance().getFirst();

        assertThat(chick.identifier())
            .extracting(TradeProductInstance.Identifier::typeCode, TradeProductInstance.Identifier::content)
            .containsExactly(
                tuple("FLOCK_ID", "FLOCK-2026-001"),
                tuple("CLASSIFICATION", "LAYING_PULLETS"),
                tuple("DESCRIPTION", "Brown feathered"),
                tuple("IDENTIFICATION_DETAILS", "Hatchery batch 12"),
                tuple("HATCHING_DATE", "2026-03-27"));
        assertThat(chick.identifier())
            .extracting(TradeProductInstance.Identifier::urlId)
            .containsOnly("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
    }

    @Test
    void shouldSkipIdentifierLeftUnanswered_asTheJourneySavesItAsAnEmptyString() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-BLK002",
            Species.builder().value("1148346").text("Bos taurus")
                .earTag("UK123456789012").passport("")
                .animalIdentifiers(List.of(AnimalIdentifier.builder()
                    .answer("EAR_TAG", "UK123456789012").answer("PASSPORT", "").build()))
                .build());

        List<TradeProductInstance> instances = firstLineOf(notificationAggregate).individualTradeProductInstance();

        assertThat(instances).singleElement().satisfies(cow ->
            assertThat(cow.identifier()).singleElement().satisfies(earTag -> {
                assertThat(earTag.typeCode()).isEqualTo("EAR_TAG");
                assertThat(earTag.content()).isEqualTo("UK123456789012");
            }));
    }

    @ParameterizedTest
    @CsvSource({"VESSEL,705", "RAILWAY,720", "ROAD_VEHICLE,730", "AIRPLANE,740"})
    void shouldInferTransportDocumentTypeFromMeansOfTransport(MeansOfTransport means, String expectedTypeCode) {
        List<ReferencedDocument> documents = transportDocumentsFor(
            Transport.builder().meansOfTransport(means).transportDocumentReference("DOC-1").build());

        assertThat(documents).singleElement().satisfies(doc -> {
            assertThat(doc.typeCode()).isEqualTo(expectedTypeCode);
            assertThat(doc.identifier()).isEqualTo("DOC-1");
        });
    }

    @Test
    void shouldLeaveTransportDocumentTypeUnset_whenMeansOfTransportUnknown() {
        List<ReferencedDocument> documents = transportDocumentsFor(
            Transport.builder().transportDocumentReference("DOC-1").build());

        assertThat(documents).singleElement().satisfies(doc -> {
            assertThat(doc.typeCode()).isNull();
            assertThat(doc.identifier()).isEqualTo("DOC-1");
        });
    }

    @Test
    void shouldOmitTransportDocument_whenReferenceBlank() {
        assertThat(transportDocumentsFor(Transport.builder()
            .meansOfTransport(MeansOfTransport.VESSEL).transportDocumentReference(" ").build())).isNull();
    }

    @Test
    void shouldOmitTransitTradeCountry_whenNoCountriesTransited() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-TRN001")
            .notification(Notification.builder()
                .transport(Transport.builder().transitedCountries(List.of()).build())
                .build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().transitTradeCountry()).isNull();
    }

    @Test
    void shouldOmitFinalDestinationLocationSubdivisionAndRegionCode_whenBlank() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-BLK001")
            .notification(Notification.builder()
                .origin(Origin.builder().countryCode("FR").countrySubdivisionCode(" ").requiresRegionCode("false").internalReference("Imports456_GB").regionOfOriginCode(" ").build())
                .cphNumber(" ")
                .build())
            .build();

        SpecifiedConsignment consignment = mapper.toGbnAgEventData(notificationAggregate, 1, List.of()).specifiedConsignment();

        assertThat(consignment.finalDestinationLocation()).isNull();
        assertThat(consignment.originCountry().subordinateTradeCountrySubDivision()).isNull();
        assertThat(consignment.originCountry().regionOfOriginCode()).isNull();
    }

    @Test
    void shouldCarryRegionOfOriginCodeWithoutSubdivision_whenWholeCountryOrigin() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-WHL001")
            .notification(Notification.builder()
                .origin(Origin.builder().countryCode("FR").requiresRegionCode("yes").regionOfOriginCode("FR-12345").build())
                .build())
            .build();

        TradeCountry originCountry = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().originCountry();

        assertThat(originCountry.code().value()).isEqualTo("FR");
        assertThat(originCountry.subordinateTradeCountrySubDivision()).isNull();
        assertThat(originCountry.regionOfOriginCode()).isEqualTo("FR-12345");
    }

    @Test
    void shouldCarrySubdivisionWithoutRegionOfOriginCode_whenNoCodeOnCertificate() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-SUB001")
            .notification(Notification.builder()
                .origin(Origin.builder().countryCode("ES").countrySubdivisionCode("ES-CN").requiresRegionCode("false").build())
                .build())
            .build();

        TradeCountry originCountry = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().originCountry();

        assertThat(originCountry.subordinateTradeCountrySubDivision()).singleElement()
            .satisfies(region -> assertThat(region.identifier()).isEqualTo("ES-CN"));
        assertThat(originCountry.regionOfOriginCode()).isNull();
    }

    @Test
    void shouldCarryNeitherSubdivisionNorRegionOfOriginCode_onTransitCountries() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-TRN002")
            .notification(Notification.builder()
                .transport(Transport.builder().transitedCountries(List.of("FR", "BE")).build())
                .build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().transitTradeCountry())
            .extracting(TradeCountry::subordinateTradeCountrySubDivision, TradeCountry::regionOfOriginCode)
            .containsOnly(tuple(null, null));
    }

    // The frontend keeps a code entered before the trader answered "no", so a stored code alone
    // must not reach the event.
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"no", "No", "false"})
    void shouldNotCarryStoredRegionOfOriginCode_whenRequirementIsNotYes(String requiresRegionCode) {
        assertThat(originCountryFor(Origin.builder().countryCode("FR")
            .requiresRegionCode(requiresRegionCode).regionOfOriginCode("FR-12345").build())
            .regionOfOriginCode()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "YES"})
    void shouldCarryRegionOfOriginCode_whenRequirementIsYesInAnyCase(String requiresRegionCode) {
        assertThat(originCountryFor(Origin.builder().countryCode("FR")
            .requiresRegionCode(requiresRegionCode).regionOfOriginCode("FR-12345").build())
            .regionOfOriginCode()).isEqualTo("FR-12345");
    }

    @Test
    void shouldCarryUnweanedAnimalsAsTrue_whenAnswerIsYes() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-UNW002")
            .notification(Notification.builder()
                .additionalDetails(new AdditionalDetails("SLAUGHTER", "yes"))
                .build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().isOrHasUnweanedAnimals()).isTrue();
    }

    @Test
    void shouldCarryUnweanedAnimalsAsFalse_whenAnswerIsNo() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-UNW001")
            .notification(Notification.builder()
                .additionalDetails(new AdditionalDetails("SLAUGHTER", "no"))
                .build())
            .build();

        assertThat(mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().isOrHasUnweanedAnimals()).isFalse();
    }

    @Test
    void shouldOmitAbsentSubdivisionAndRegionOfOriginCode_whenSerialised() {
        TradeCountry wholeCountry = originCountryFor(Origin.builder().countryCode("FR").requiresRegionCode("no").build());
        TradeCountry subdivision = originCountryFor(Origin.builder().countryCode("ES").countrySubdivisionCode("ES-CN").build());

        JsonNode wholeCountryJson = new ObjectMapper().valueToTree(wholeCountry);
        JsonNode subdivisionJson = new ObjectMapper().valueToTree(subdivision);

        assertThat(wholeCountryJson.has("subordinateTradeCountrySubDivision")).isFalse();
        assertThat(wholeCountryJson.has("regionOfOriginCode")).isFalse();
        assertThat(subdivisionJson.has("regionOfOriginCode")).isFalse();
        assertThat(subdivisionJson.path("subordinateTradeCountrySubDivision").path(0).fieldNames())
            .toIterable().containsExactlyInAnyOrder("identifier", "urlId", "functionTypeCode");
    }

    private TradeCountry originCountryFor(Origin origin) {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-ORG001")
            .notification(Notification.builder().origin(origin).build())
            .build();
        return mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().originCountry();
    }

    private List<ReferencedDocument> transportDocumentsFor(Transport transport) {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-DOC001")
            .notification(Notification.builder().transport(transport).build())
            .build();
        return mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().mainCarriageLogisticsTransportMovement().getFirst()
            .transportContractRelatedReferencedDocument();
    }

    @Test
    void shouldMapIdentifiersToNull_whenSpeciesCarriesNoEarTagPassportOrMicrochip() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-SPC002",
            Species.builder().value("BOV").text("Cattle").build());

        List<TradeProductInstance> instances = firstLineOf(notificationAggregate)
            .individualTradeProductInstance();

        assertThat(instances).singleElement().satisfies(instance -> {
            assertThat(instance.identifier()).isNull();
            assertThat(instance.name()).isNull();
            assertThat(instance.permanentLocation()).isNull();
        });
    }

    @Test
    void shouldMapMicrochipOnly_whenSpeciesCarriesNoEarTagOrPassport() {
        NotificationAggregate notificationAggregate = speciesNotification("GBN-AG-26-SPC003",
            Species.builder().value("CAN").text("Dogs").microchip("900123456789012").build());

        List<TradeProductInstance> instances = firstLineOf(notificationAggregate)
            .individualTradeProductInstance();

        assertThat(instances).singleElement().satisfies(instance ->
            assertThat(instance.identifier()).singleElement().satisfies(microchip -> {
                assertThat(microchip.typeCode()).isEqualTo("MICROCHIP");
                assertThat(microchip.content()).isEqualTo("900123456789012");
                assertThat(microchip.urlId()).isEqualTo("https://codelists.tbc.defra.gov.uk/animal_identifier_types");
            }));
    }

    private static NotificationAggregate speciesNotification(String reference, Species species) {
        return NotificationAggregate.builder()
            .referenceNumber(reference)
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .species(List.of(species))
                        .build()))
                .build())
            .build();
    }

    private TradeLineItem firstLineOf(NotificationAggregate notificationAggregate) {
        return mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst()
            .includedTradeLineItem().getFirst();
    }

    @Test
    void shouldMapEachCommodityEntryToTradeLinesWithMatchingNameAndCnCode() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-MULTI")
            .notification(Notification.builder()
                .commodities(List.of(
                    Commodity.builder()
                        .name("Cow")
                        .commodityCode("0102")
                        .description("Live bovine animals")
                        .species(List.of(Species.builder()
                            .value("1148346")
                            .text("Bos taurus")
                            .commonName("Domestic cattle")
                            .noOfAnimals(1L)
                            .noOfPackages(1)
                            .build()))
                        .build(),
                    Commodity.builder()
                        .name("Cat")
                        .commodityCode("01061900")
                        .description("Other live animals")
                        .species(List.of(Species.builder()
                            .value("923501")
                            .text("Felis catus")
                            .commonName("Cat")
                            .noOfAnimals(1L)
                            .noOfPackages(1)
                            .build()))
                        .build()))
                .build())
            .build();

        List<TradeLineItem> lines = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().includedConsignmentItem().getFirst().includedTradeLineItem();

        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).commonName()).isEqualTo("Domestic cattle");
        assertThat(lines.get(0).description()).containsExactly("Live bovine animals");
        assertThat(lines.get(0).applicableClassification().getFirst().classCode().value()).isEqualTo("0102");
        assertThat(lines.get(1).commonName()).isEqualTo("Cat");
        assertThat(lines.get(1).description()).containsExactly("Other live animals");
        assertThat(lines.get(1).applicableClassification().getFirst().classCode().value()).isEqualTo("01061900");
    }

    @Test
    void shouldOmitClassification_whenComplementHasNoCommodityCode() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-NOCODE")
            .notification(Notification.builder()
                .commodities(List.of(Commodity.builder()
                        .totalNoOfAnimals(1L)
                        .totalNoOfPackages(1)
                        .species(List.of(Species.builder()
                            .value("1148346")
                            .text("Bos taurus")
                            .noOfAnimals(1L)
                            .noOfPackages(1)
                            .build()))
                        .build()))
                .build())
            .build();

        TradeLineItem line = firstLineOf(notificationAggregate);
        assertThat(line.applicableClassification()).isNull();
    }

    private static NotificationAggregate fullyPopulatedNotification() {
        return NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-7K8M2P")
            .status(NotificationStatus.SUBMITTED)
            .updated(Instant.parse("2026-05-21T10:15:00Z"))
            .notification(Notification.builder()
                .origin(Origin.builder().countryCode("ES").countrySubdivisionCode("ES-CN").requiresRegionCode("yes").internalReference("Imports456_GB").regionOfOriginCode("ES-12345").build())
                .reasonForImport("internalMarket")
                .purposeInInternalMarket("breeding")
                .additionalDetails(new AdditionalDetails("further-keeping", "yes"))
                .consignor(party("Astra Rosales",
                    Address.builder()
                        .addressLine1("43 East Hague Extension")
                        .addressLine2("Delectus sit odio p")
                        .townOrCity("Quas occaecat ut ear")
                        .county("Soleure")
                        .postcode("2051")
                        .countryCode("CH")
                        .build()))
                .consignee(party("Linus George Ltd", simpleAddress("558 Oak Street", "CH")))
                .destination(party("Linus George Ltd", simpleAddress("558 Oak Street", "CH")))
                .importer(party("GB Animal Imports", simpleAddress("5 Port Way", "GB")))
                .placeOfOrigin(party("Granja del Valle de Tenerife", simpleAddress("Camino La Hornera 12", "ES")))
                .cphNumber("CPH19876")
                .commodities(List.of(Commodity.builder()
                    .name("Cow")
                    .commodityCode("01020000")
                    .description("Live bovine animals")
                    .totalNoOfAnimals(20L)
                    .totalNoOfPackages(1)
                    .species(List.of(Species.builder()
                        .value("1148346")
                        .text("Bos taurus")
                        .commonName("Domestic cattle")
                        .noOfAnimals(20L)
                        .noOfPackages(1)
                        .earTag("UK01234567890")
                        .passport("UK0123456700999")
                        .animalIdentifiers(List.of(
                            AnimalIdentifier.builder()
                                .answer("EAR_TAG", "UK01234567890").answer("PASSPORT", "UK0123456700999").build(),
                            AnimalIdentifier.builder()
                                .answer("EAR_TAG", "UK01234567891").answer("PASSPORT", "UK0123456700998").build()))
                        .build()))
                    .build()))
                .transport(Transport.builder()
                    .portOfEntry("GBDVR")
                    .arrivalDate(LocalDate.parse("2026-05-06"))
                    .meansOfTransport(MeansOfTransport.ROAD_VEHICLE)
                    .transportIdentification("AB-1234")
                    .transportDocumentReference("CMR-2026-884721")
                    .transitedCountries(List.of("BE", "DE"))
                    .transporter(Transporter.builder()
                        .name("Acme Transport Ltd")
                        .address(simpleAddress("1 Haulage Way", "GB"))
                        .approvalNumber("UK-TR-123456")
                        .type("Commercial")
                        .build())
                    .build())
                .build())
            .build();
    }

    @Test
    void shouldMapInlineParty_toConsignorNameAndPostalAddress() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-REFRES")
            .notification(Notification.builder()
                .consignor(ConsignmentParty.builder()
                    .name("Astra Rosales")
                    .address(Address.builder()
                        .addressLine1("43 East Hague Extension")
                        .townOrCity("Vernier")
                        .postcode("30055")
                        .countryCode("CH")
                        .build())
                    .build())
                .build())
            .build();

        TradeParty consignor = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().consignorParty();

        assertThat(consignor.name()).isEqualTo("Astra Rosales");
        assertThat(consignor.postalAddress().lineOne()).isEqualTo("43 East Hague Extension");
        assertThat(consignor.postalAddress().cityName()).isEqualTo("Vernier");
        assertThat(consignor.postalAddress().countryId()).isEqualTo("CH");
    }

    @Test
    void shouldMapPartyEmailAndPhoneToDefinedContact() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-CONTACT")
            .notification(Notification.builder()
                .consignor(ConsignmentParty.builder()
                    .name("Astra Rosales")
                    .email("astra@example.com")
                    .phone("01632 960111")
                    .address(simpleAddress("43 East Hague Extension", "CH"))
                    .build())
                .build())
            .build();

        TradeParty consignor = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().consignorParty();

        assertThat(consignor.definedContact()).singleElement().satisfies(contact -> {
            assertThat(contact.emailURIUniversalCommunication()).isEqualTo("astra@example.com");
            assertThat(contact.telephoneUniversalCommunication()).isEqualTo("01632 960111");
            assertThat(contact.personName()).isNull();
        });
    }

    @Test
    void shouldMapDefinedContact_whenOnlyOneOfEmailOrPhoneIsHeld() {
        NotificationAggregate notificationAggregate = NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-PHONLY")
            .notification(Notification.builder()
                .consignor(ConsignmentParty.builder()
                    .name("Astra Rosales")
                    .phone("01632 960111")
                    .address(simpleAddress("43 East Hague Extension", "CH"))
                    .build())
                .build())
            .build();

        TradeParty consignor = mapper.toGbnAgEventData(notificationAggregate, 1, List.of())
            .specifiedConsignment().consignorParty();

        assertThat(consignor.definedContact()).singleElement().satisfies(contact -> {
            assertThat(contact.telephoneUniversalCommunication()).isEqualTo("01632 960111");
            assertThat(contact.emailURIUniversalCommunication()).isNull();
        });
    }

    private static ConsignmentParty party(String name, Address address) {
        return ConsignmentParty.builder().name(name).address(address).build();
    }

    private static Address simpleAddress(String line1, String countryCode) {
        return Address.builder().addressLine1(line1).countryCode(countryCode).build();
    }

    private static AccompanyingDocument accompanyingDocument(DocumentType type, String reference, String dateOfIssue) {
        return AccompanyingDocument.builder()
            .documentType(type)
            .documentReference(reference)
            .dateOfIssue(LocalDate.parse(dateOfIssue))
            .scanStatus(ScanStatus.COMPLETE)
            .build();
    }
}
