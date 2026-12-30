package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;
import static uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER;
import static uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter.TRACE_ID_HEADER_PROPERTY;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.consignors;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.destinations;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.species;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.transporters;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.defra.trade.imports.animals.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;

@WebMvcTest(NotificationController.class)
@AutoConfigureMockMvc(addFilters = true)
@Import(TraderOrganisationHeaderFilter.class)
@TestPropertySource(properties = {
    "admin.secret=test-secret",
    "app.base-url=http://localhost:8085",
    "outbox.sns.topic-arn=arn:aws:sns:eu-west-2:000000000000:unit-test-outbox.fifo"
})
class NotificationControllerTest {

    private static final String ORG_ID = "5900002";

    private static final String REF_1 = "GBN-AG-26-ABC001";
    private static final String REF_2 = "GBN-AG-26-ABC002";
    private static final String REF_3 = "GBN-AG-26-ABC003";
    private static final String NONEXISTENT_REF = "GBN-AG-00-000000";

    @Autowired
    private MockMvc mockMvc;

    @Value(TRACE_ID_HEADER_PROPERTY)
    private String traceIdHeader;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private NotificationService notificationService;

    @Nested
    class ReplaceNotification {

        @Test
        void replace_shouldPassTheActorThroughToTheEditEvent() throws Exception {
            NotificationDto notificationDto = NotificationDto.builder()
                .referenceNumber(REF_1)
                .consignor(ConsignmentParty.builder().name("Astra Rosales").build())
                .build();
            SaveNotificationDto body = SaveNotificationDto.builder()
                .notification(notificationDto)
                .actor(ActorRequest.builder().organisationId("org-001").build())
                .build();

            NotificationAggregate replaced = new NotificationAggregate();
            replaced.setReferenceNumber(REF_1);
            when(notificationService.replace(eq(REF_1), any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(replaced);

            mockMvc.perform(put("/notifications/{referenceNumber}", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1));

            verify(notificationService).replace(
                eq(REF_1), any(NotificationDto.class), any(),
                argThat(actor -> actor != null && ORG_ID.equals(actor.getOrganisationId())),
                eq(ORG_ID));
        }

        @Test
        void replace_shouldPassANullActor_whenTheBodyCarriesNone() throws Exception {
            SaveNotificationDto body = SaveNotificationDto.of(
                NotificationDto.builder().referenceNumber(REF_1).build());

            NotificationAggregate replaced = new NotificationAggregate();
            replaced.setReferenceNumber(REF_1);
            when(notificationService.replace(eq(REF_1), any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(replaced);

            mockMvc.perform(put("/notifications/{referenceNumber}", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());

            verify(notificationService).replace(
                eq(REF_1), any(NotificationDto.class), any(), eq(null), anyString());
        }
    }

    @Nested
    class PostNotification {

        @Test
        void post_shouldCreateNotificationAndReturnReferenceNumber() throws Exception {
            // Given
            Origin origin = Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("CUSTOMER-REF-123")
                .build();
            Species species = species();
            Commodity complement = Commodity.builder()
                .name("Live bovine animals")
                .totalNoOfAnimals(5L)
                .species(List.of(species))
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(origin)
                .commodities(List.of(complement))
                .reasonForImport("PERMANENT")
                .consignor(consignors().getFirst())
                .destination(destinations().getFirst())
                .transport(Transport.builder().transporter(transporters().getFirst()).build())
                .build();

            NotificationAggregate savedNotification = new NotificationAggregate();
            savedNotification.setNotification(new Notification());
            savedNotification.setId("507f1f77bcf86cd799439011");
            savedNotification.setReferenceNumber(REF_1);
            savedNotification.getNotification().setOrigin(origin);
            savedNotification.getNotification().setCommodities(List.of(complement));
            savedNotification.getNotification().setReasonForImport("PERMANENT");
            savedNotification.getNotification().setConsignor(consignors().getFirst());
            savedNotification.getNotification().setDestination(destinations().getFirst());
            savedNotification.getNotification().setTransport(Transport.builder().transporter(transporters().getFirst()).build());

            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(savedNotification);

            // When & Then
            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("507f1f77bcf86cd799439011"))
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.notification.origin.countryCode").value("GB"))
                .andExpect(jsonPath("$.notification.origin.internalReference").value("CUSTOMER-REF-123"))
                .andExpect(jsonPath("$.notification.commodities[0].name").value("Live bovine animals"))
                .andExpect(jsonPath("$.notification.commodities[0].species[0].value").value("BOV"))
                .andExpect(jsonPath("$.notification.commodities[0].species[0].earTag").value(
                    "UK01234567890"))
                .andExpect(jsonPath("$.notification.commodities[0].species[0].passport").value(
                    "UK0123456700999"))
                .andExpect(jsonPath("$.notification.commodities[0].species[0].microchip").value(
                    "900123456789012"))
                .andExpect(jsonPath("$.notification.reasonForImport").value("PERMANENT"))
                .andExpect(jsonPath("$.notification.consignor.name").value(consignors().getFirst().getName()))
                .andExpect(jsonPath("$.notification.consignor.address").value(consignors().getFirst().getAddress()))
                .andExpect(jsonPath("$.notification.destination.name").value(destinations().getFirst().getName()))
                .andExpect(jsonPath("$.notification.destination.address").value(destinations().getFirst().getAddress()))
                .andExpect(jsonPath("$.notification.transport.transporter.name").value(transporters().getFirst().getName()))
                .andExpect(jsonPath("$.notification.transport.transporter.address").value(transporters().getFirst().getAddress()))
                .andExpect(jsonPath("$.notification.transport.transporter.approvalNumber").value(transporters().getFirst().getApprovalNumber()))
                .andExpect(jsonPath("$.notification.transport.transporter.type").value(transporters().getFirst().getType()));
        }

        @Test
        void post_shouldAcceptNotificationWithAllOriginFields() throws Exception {
            // Given
            Origin origin = Origin.builder()
                .countryCode("FR")
                .requiresRegionCode("false")
                .internalReference("INTERNAL-456")
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(origin)
                .build();

            NotificationAggregate savedNotification = new NotificationAggregate();
            savedNotification.setNotification(new Notification());
            savedNotification.setId("507f1f77bcf86cd799439012");
            savedNotification.setReferenceNumber(REF_2);
            savedNotification.getNotification().setOrigin(origin);

            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(savedNotification);

            // When & Then
            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("507f1f77bcf86cd799439012"))
                .andExpect(jsonPath("$.referenceNumber").value(REF_2))
                .andExpect(jsonPath("$.notification.origin.countryCode").value("FR"))
                .andExpect(jsonPath("$.notification.origin.internalReference").value("INTERNAL-456"));
        }

        @Test
        void post_shouldAcceptNotificationWithCountrySubdivisionCode() throws Exception {
            Origin origin = Origin.builder()
                .countryCode("ES")
                .countrySubdivisionCode("ES-CN")
                .requiresRegionCode("no")
                .internalReference("INTERNAL-CN")
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(origin)
                .build();

            NotificationAggregate savedNotification = new NotificationAggregate();
            savedNotification.setNotification(new Notification());
            savedNotification.setId("507f1f77bcf86cd799439088");
            savedNotification.setReferenceNumber(REF_2);
            savedNotification.getNotification().setOrigin(origin);

            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(savedNotification);

            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification.origin.countryCode").value("ES"))
                .andExpect(jsonPath("$.notification.origin.countrySubdivisionCode").value("ES-CN"))
                .andExpect(jsonPath("$.notification.origin.internalReference").value("INTERNAL-CN"));
        }

        @Test
        void post_shouldAcceptNotificationWithRegionOfOriginCodeAndPerUnitAnimalIdentifiers() throws Exception {
            // Given
            Origin origin = Origin.builder()
                .countryCode("FR")
                .requiresRegionCode("yes")
                .internalReference("INTERNAL-789")
                .regionOfOriginCode("FR-75")
                .build();
            AnimalIdentifier firstUnit = AnimalIdentifier.builder()
                .answer("EAR_TAG", "UK123456789012")
                .answer("PASSPORT", "UK123456789")
                .answer("TATTOO", "AB1234")
                .build();
            AnimalIdentifier secondUnit = AnimalIdentifier.builder()
                .horseName("Silver")
                .answer("MICROCHIP", "900123456789012")
                .answer("IDENTIFICATION_DETAILS", "Scar on left flank")
                .answer("DESCRIPTION", "Brown and white patches")
                .permanentAddress(ConsignmentParty.builder()
                    .name("Owner")
                    .address(Address.builder().addressLine1("8 Stable Close").countryCode("GB").build())
                    .build())
                .build();
            Species species = Species.builder()
                .value("BOV")
                .text("Bovine")
                .earTag("UK123456789012")
                .passport("UK123456789")
                .animalIdentifiers(List.of(firstUnit, secondUnit))
                .build();
            Commodity complement = Commodity.builder()
                .name("Cow")
                .totalNoOfAnimals(2L)
                .totalNoOfPackages(1)
                .species(List.of(species))
                .build();
            Transport transport = Transport.builder()
                .portOfEntry("GB DVR")
                .arrivalDate(LocalDate.parse("2026-12-19"))
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(origin)
                .commodities(List.of(complement))
                .purposeInInternalMarket("Breeding")
                .destinationCountry("DE")
                .portOfExit("GB DVR")
                .exitDate(LocalDate.parse("2026-12-20"))
                .transport(transport)
                .build();

            NotificationAggregate savedNotification = new NotificationAggregate();
            savedNotification.setNotification(new Notification());
            savedNotification.setId("507f1f77bcf86cd799439099");
            savedNotification.setReferenceNumber(REF_3);
            savedNotification.getNotification().setOrigin(origin);
            savedNotification.getNotification().setCommodities(List.of(complement));
            savedNotification.getNotification().setPurposeInInternalMarket("Breeding");
            savedNotification.getNotification().setDestinationCountry("DE");
            savedNotification.getNotification().setPortOfExit("GB DVR");
            savedNotification.getNotification().setExitDate(LocalDate.parse("2026-12-20"));
            savedNotification.getNotification().setTransport(transport);

            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(savedNotification);

            // When & Then
            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification.origin.regionOfOriginCode").value("FR-75"))
                .andExpect(jsonPath("$.notification.purposeInInternalMarket").value("Breeding"))
                .andExpect(jsonPath("$.notification.destinationCountry").value("DE"))
                .andExpect(jsonPath("$.notification.portOfExit").value("GB DVR"))
                .andExpect(jsonPath("$.notification.exitDate").value("2026-12-20"))
                .andExpect(jsonPath("$.notification.transport.arrivalDate").value("2026-12-19"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[0].answers.EAR_TAG")
                    .value("UK123456789012"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[0].answers.PASSPORT")
                    .value("UK123456789"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[0].answers.TATTOO")
                    .value("AB1234"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].horseName")
                    .value("Silver"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].answers.MICROCHIP")
                    .value("900123456789012"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].answers.IDENTIFICATION_DETAILS")
                    .value("Scar on left flank"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].answers.DESCRIPTION")
                    .value("Brown and white patches"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].permanentAddress.name")
                    .value("Owner"))
                .andExpect(jsonPath(
                    "$.notification.commodities[0].species[0].animalIdentifiers[1].permanentAddress.address.addressLine1")
                    .value("8 Stable Close"));
        }

        @Test
        void post_shouldAcceptNotificationWithExistingId() throws Exception {
            // Given
            String existingId = "507f1f77bcf86cd799439011";
            Origin origin = Origin.builder()
                .countryCode("DE")
                .requiresRegionCode("true")
                .internalReference("UPDATE-REF")
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .referenceNumber(REF_3)
                .origin(origin)
                .build();

            NotificationAggregate savedNotification = new NotificationAggregate();
            savedNotification.setNotification(new Notification());
            savedNotification.setId(existingId);
            savedNotification.setReferenceNumber(REF_3);
            savedNotification.getNotification().setOrigin(origin);

            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(savedNotification);

            // When & Then
            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(existingId))
                .andExpect(jsonPath("$.referenceNumber").value(REF_3))
                .andExpect(jsonPath("$.notification.origin.countryCode").value("DE"))
                .andExpect(jsonPath("$.notification.origin.internalReference").value("UPDATE-REF"));
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "{\"notification\":{\"transport\":{\"arrivalDate\":\"2026-12-12T00:00:00Z\"}}}",
            "{\"notification\":{\"transport\":{\"arrivalDate\":\"2026-12-12T00:00:00\"}}}",
            "{\"notification\":{\"transport\":{\"arrivalDate\":\"2026-12-12T00:00:00+01:00\"}}}",
            "{\"notification\":{\"exitDate\":\"2026-12-12T00:00:00Z\"}}",
            "{\"notification\":{\"exitDate\":\"2026-12-12T00:00:00\"}}",
            "{\"notification\":{\"exitDate\":\"2026-12-12T00:00:00+01:00\"}}"
        })
        void post_shouldReturn400_whenADateOnlyFieldCarriesATimeOrAnOffset(String body)
            throws Exception {
            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(body))
                .andExpect(status().isBadRequest());

            verify(notificationService, never()).saveNotification(any(), any(), any(), any());
        }

        @Test
        void post_shouldBindTheCalendarDate_whenADateOnlyFieldIsADate() throws Exception {
            LocalDate arrivalDate = LocalDate.parse("2026-12-12");
            LocalDate exitDate = LocalDate.parse("2026-12-13");
            NotificationAggregate saved = new NotificationAggregate();
            saved.setReferenceNumber(REF_1);
            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(saved);

            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content("{\"notification\":{\"transport\":{\"arrivalDate\":\"" + arrivalDate
                        + "\"},\"exitDate\":\"" + exitDate + "\"}}"))
                .andExpect(status().isOk());

            ArgumentCaptor<NotificationDto> captor = ArgumentCaptor.forClass(NotificationDto.class);
            verify(notificationService).saveNotification(captor.capture(), any(), any(), eq(ORG_ID));
            assertThat(captor.getValue().getTransport().getArrivalDate()).isEqualTo(arrivalDate);
            assertThat(captor.getValue().getExitDate()).isEqualTo(exitDate);
        }

        @Test
        void post_shouldForwardTraceIdHeader_toSaveNotification() throws Exception {
            // Given
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF").build())
                .build();
            NotificationAggregate saved = new NotificationAggregate();
            saved.setReferenceNumber(REF_1);
            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(saved);

            // When & Then
            mockMvc.perform(post("/notifications")
                    .header(traceIdHeader,"my-trace-id")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder().notification(notificationDto).build())))
                .andExpect(status().isOk());

            verify(notificationService).saveNotification(any(NotificationDto.class), eq("my-trace-id"), eq(null), eq(ORG_ID));
        }

        @Test
        void post_shouldPassActorToService_whenActorProvided() throws Exception {
            NotificationDto notificationDto = NotificationDto.builder()
                .referenceNumber(REF_1)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF").build())
                .build();
            NotificationAggregate saved = new NotificationAggregate();
            saved.setReferenceNumber(REF_1);
            when(notificationService.saveNotification(any(NotificationDto.class), any(), any(), anyString()))
                .thenReturn(saved);

            ActorRequest actorRequest = ActorRequest.builder()
                .id("contact-guid-001")
                .source("dynamics-contact")
                .userType("B2C")
                .displayName("Jane Farmer")
                .organisationId("org-001")
                .build();

            mockMvc.perform(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(objectMapper.writeValueAsString(
                        SaveNotificationDto.builder()
                            .notification(notificationDto)
                            .actor(actorRequest)
                            .build())))
                .andExpect(status().isOk());

            verify(notificationService).saveNotification(
                any(NotificationDto.class),
                anyString(),
                argThat(a -> a != null
                    && "contact-guid-001".equals(a.getId())
                    && "dynamics-contact".equals(a.getSource())
                    && "B2C".equals(a.getUserType())
                    && "Jane Farmer".equals(a.getDisplayName())
                    && ORG_ID.equals(a.getOrganisationId())), eq(ORG_ID));
        }

    }

    @Nested
    class CopyNotification {

        @Test
        void copy_shouldReturn200WithNewDraftNotification() throws Exception {
            // Given
            NotificationAggregate newNotification = new NotificationAggregate();
            newNotification.setId("507f1f77bcf86cd799439099");
            newNotification.setReferenceNumber(REF_2);
            newNotification.setStatus(NotificationStatus.DRAFT);

            when(notificationService.copyNotification(eq(REF_1), eq(0L), any(), any(), anyString())).thenReturn(newNotification);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "0")
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("507f1f77bcf86cd799439099"))
                .andExpect(jsonPath("$.referenceNumber").value(REF_2))
                .andExpect(jsonPath("$.status").value("DRAFT"));
        }

        @Test
        void copy_shouldLogTheReferenceAndTheExpectedConcurrencyTokenUnderAFixedMessage() {
            NotificationAggregate newNotification = new NotificationAggregate();
            newNotification.setReferenceNumber(REF_2);
            when(notificationService.copyNotification(eq(REF_1), eq(0L), any(), any(), anyString()))
                .thenReturn(newNotification);

            List<ILoggingEvent> lines = loggedBy(NotificationController.class, () ->
                mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                        .queryParam("concurrencyToken", "0")
                        .header(ORGANISATION_ID_HEADER, ORG_ID))
                    .andExpect(status().isOk()));

            assertOneLineWithFields(
                lines,
                Level.INFO,
                "Notification copy requested",
                Map.of(
                    "event.reference", REF_1,
                    "tenant.message", "expectedConcurrencyToken 0"));
        }

        @Test
        void copy_shouldReturn404_whenSourceNotFound() throws Exception {
            when(notificationService.copyNotification(eq(REF_1), eq(0L), any(), any(), anyString()))
                .thenThrow(new NotFoundException("not found"));

            mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "0")
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("not found"));
        }

        @Test
        void copy_shouldReturn400_whenSourceIsNotCopyable() throws Exception {
            when(notificationService.copyNotification(eq(REF_1), eq(0L), any(), any(), anyString()))
                .thenThrow(new BadRequestException("not copyable"));

            mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "0")
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("not copyable"));
        }

        @Test
        void copy_shouldPassTraceIdAsCorrelationId() throws Exception {
            NotificationAggregate copied = new NotificationAggregate();
            copied.setReferenceNumber(REF_2);
            when(notificationService.copyNotification(eq(REF_1), eq(0L), eq("trace-copy-001"), eq(null), eq(ORG_ID)))
                .thenReturn(copied);

            mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "0")
                    .header(traceIdHeader,"trace-copy-001")
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).copyNotification(REF_1, 0L, "trace-copy-001", null, ORG_ID);
        }

        @Test
        void copy_shouldPassActorToService_whenActorBodyProvided() throws Exception {
            NotificationAggregate copied = new NotificationAggregate();
            copied.setReferenceNumber(REF_2);
            when(notificationService.copyNotification(eq(REF_1), eq(0L), any(), any(), anyString()))
                .thenReturn(copied);

            String actorBody = """
                {
                    "id": "contact-guid-001",
                    "source": "dynamics-contact",
                    "userType": "B2C",
                    "displayName": "Jane Farmer",
                    "organisationId": "org-001"
                }
                """;

            mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "0")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(actorBody))
                .andExpect(status().isOk());

            verify(notificationService).copyNotification(
                eq(REF_1), eq(0L), anyString(),
                argThat(a -> a != null && ORG_ID.equals(a.getOrganisationId())),
                eq(ORG_ID));
        }
    }

    @Nested
    class SubmitNotification {

        private static final Long SUBMIT_TOKEN = 3L;

        @Test
        void submit_shouldReturn400_whenConcurrencyTokenMissing() throws Exception {
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.concurrencyToken").exists());

            verifyNoInteractions(notificationService);
        }

        @Test
        void submit_shouldReturn400_whenConcurrencyTokenNotANumber() throws Exception {
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", "not-a-number")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.concurrencyToken").exists());

            verifyNoInteractions(notificationService);
        }

        @Test
        void submit_shouldReturn409_whenConcurrencyTokenIsStale() throws Exception {
            when(notificationService.submitNotification(eq(REF_1), eq(SUBMIT_TOKEN), anyString(), any(), anyString()))
                .thenThrow(new OptimisticLockingFailureException("stale"));

            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_CONCURRENCY_TOKEN"));
        }

        @Test
        void submit_shouldReturn200WithSubmittedNotification() throws Exception {
            // Given
            NotificationAggregate submitted = new NotificationAggregate();
            submitted.setId("notif-id-001");
            submitted.setReferenceNumber(REF_1);
            submitted.setStatus(NotificationStatus.SUBMITTED);

            when(notificationService.submitNotification(eq(REF_1), eq(SUBMIT_TOKEN), anyString(), any(), anyString()))
                .thenReturn(submitted);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));
        }

        @Test
        void submit_shouldPassTraceIdAsCorrelationId() throws Exception {
            // Given
            NotificationAggregate submitted = new NotificationAggregate();
            submitted.setId("notif-id-001");
            submitted.setReferenceNumber(REF_1);
            submitted.setStatus(NotificationStatus.SUBMITTED);

            when(notificationService.submitNotification(eq(REF_1), eq(SUBMIT_TOKEN), eq("trace-abc"), eq(null), eq(ORG_ID)))
                .thenReturn(submitted);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .header(traceIdHeader,"trace-abc")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).submitNotification(REF_1, SUBMIT_TOKEN, "trace-abc", null, ORG_ID);
        }

        @Test
        void submit_shouldReturn404_whenReferenceNumberUnknown() throws Exception {
            // Given
            when(notificationService.submitNotification(eq(NONEXISTENT_REF), eq(SUBMIT_TOKEN), anyString(), any(), anyString()))
                .thenThrow(new NotFoundException(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", NONEXISTENT_REF)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));
        }

        @Test
        void submit_shouldReturn400_whenNotificationNotInSubmittableState() throws Exception {
            // Given
            when(notificationService.submitNotification(eq(REF_1), eq(SUBMIT_TOKEN), anyString(), any(), anyString()))
                .thenThrow(new BadRequestException(
                    "Cannot submit notification with status: DELETED"));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot submit notification with status: DELETED"));
        }

        @Test
        void submit_shouldPassActorToService_whenActorBodyProvided() throws Exception {
            // Given
            NotificationAggregate submitted = new NotificationAggregate();
            submitted.setId("notif-id-001");
            submitted.setReferenceNumber(REF_1);
            submitted.setStatus(NotificationStatus.SUBMITTED);

            when(notificationService.submitNotification(eq(REF_1), eq(SUBMIT_TOKEN), anyString(), any(), anyString()))
                .thenReturn(submitted);

            String actorBody = """
                {
                    "id": "contact-guid-001",
                    "source": "dynamics-contact",
                    "userType": "B2C",
                    "displayName": "Jane Farmer",
                    "organisationId": "org-001"
                }
                """;

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", String.valueOf(SUBMIT_TOKEN))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(actorBody))
                .andExpect(status().isOk());

            verify(notificationService).submitNotification(
                eq(REF_1), eq(SUBMIT_TOKEN), anyString(),
                argThat(a -> a != null
                    && "contact-guid-001".equals(a.getId())
                    && "dynamics-contact".equals(a.getSource())
                    && "B2C".equals(a.getUserType())
                    && "Jane Farmer".equals(a.getDisplayName())
                    && ORG_ID.equals(a.getOrganisationId())), eq(ORG_ID));
        }
    }

    @Nested
    class AmendNotification {

        @Test
        void amend_shouldReturn200WithAmendNotification() throws Exception {
            // Given
            NotificationAggregate amended = new NotificationAggregate();
            amended.setId("notif-id-001");
            amended.setReferenceNumber(REF_1);
            amended.setStatus(NotificationStatus.AMEND);

            when(notificationService.amendNotification(eq(REF_1), anyString(), any(), anyString()))
                .thenReturn(amended);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.status").value("AMEND"));
        }

        @Test
        void amend_shouldPassTraceIdAsCorrelationId() throws Exception {
            // Given
            NotificationAggregate amended = new NotificationAggregate();
            amended.setId("notif-id-001");
            amended.setReferenceNumber(REF_1);
            amended.setStatus(NotificationStatus.AMEND);

            when(notificationService.amendNotification(eq(REF_1), eq("trace-xyz"), eq(null), eq(ORG_ID)))
                .thenReturn(amended);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/amend", REF_1)
                    .header(traceIdHeader,"trace-xyz")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).amendNotification(REF_1, "trace-xyz", null, ORG_ID);
        }

        @Test
        void amend_shouldReturn404_whenReferenceNumberUnknown() throws Exception {
            // Given
            when(notificationService.amendNotification(eq(NONEXISTENT_REF), anyString(), any(), anyString()))
                .thenThrow(new NotFoundException(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/amend", NONEXISTENT_REF)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));
        }

        @Test
        void amend_shouldReturn400_whenNotificationNotInAmendableState() throws Exception {
            // Given
            when(notificationService.amendNotification(eq(REF_1), anyString(), any(), anyString()))
                .thenThrow(new BadRequestException(
                    "Cannot amend notification with status: DRAFT"));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot amend notification with status: DRAFT"));
        }
    }

    @Nested
    class CancelAmendNotification {

        @Test
        void cancelAmend_shouldReturn200WithSubmittedNotification() throws Exception {
            // Given
            NotificationAggregate restored = new NotificationAggregate();
            restored.setId("notif-id-001");
            restored.setReferenceNumber(REF_1);
            restored.setStatus(NotificationStatus.SUBMITTED);

            when(notificationService.cancelAmendNotification(eq(REF_1), any(), any(), anyString())).thenReturn(restored);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/cancel-amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));

            verify(notificationService).cancelAmendNotification(eq(REF_1), any(), any(), eq(ORG_ID));
        }

        @Test
        void cancelAmend_shouldReturn404_whenReferenceNumberUnknown() throws Exception {
            when(notificationService.cancelAmendNotification(eq(NONEXISTENT_REF), any(), any(), anyString()))
                .thenThrow(new NotFoundException(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));

            mockMvc.perform(post("/notifications/{referenceNumber}/cancel-amend", NONEXISTENT_REF)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound());
        }

        @Test
        void cancelAmend_shouldReturn400_whenNotificationNotInAmendStatus() throws Exception {
            when(notificationService.cancelAmendNotification(eq(REF_1), any(), any(), anyString()))
                .thenThrow(new BadRequestException(
                    "Cannot cancel amendment for notification with status: SUBMITTED"));

            mockMvc.perform(post("/notifications/{referenceNumber}/cancel-amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot cancel amendment for notification with status: SUBMITTED"));
        }

        @Test
        void cancelAmend_shouldPassTraceIdAsCorrelationId() throws Exception {
            NotificationAggregate restored = new NotificationAggregate();
            restored.setReferenceNumber(REF_1);
            restored.setStatus(NotificationStatus.SUBMITTED);
            when(notificationService.cancelAmendNotification(eq(REF_1), eq("trace-cancel-001"), eq(null), eq(ORG_ID)))
                .thenReturn(restored);

            mockMvc.perform(post("/notifications/{referenceNumber}/cancel-amend", REF_1)
                    .header(traceIdHeader,"trace-cancel-001")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).cancelAmendNotification(REF_1, "trace-cancel-001", null, ORG_ID);
        }

        @Test
        void cancelAmend_shouldPassActorToService_whenActorBodyProvided() throws Exception {
            NotificationAggregate restored = new NotificationAggregate();
            restored.setReferenceNumber(REF_1);
            restored.setStatus(NotificationStatus.SUBMITTED);
            when(notificationService.cancelAmendNotification(eq(REF_1), any(), any(), anyString()))
                .thenReturn(restored);

            String actorBody = """
                {
                    "id": "contact-guid-001",
                    "source": "dynamics-contact",
                    "userType": "B2C",
                    "displayName": "Jane Farmer",
                    "organisationId": "org-001"
                }
                """;

            mockMvc.perform(post("/notifications/{referenceNumber}/cancel-amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(actorBody))
                .andExpect(status().isOk());

            verify(notificationService).cancelAmendNotification(
                eq(REF_1), anyString(),
                argThat(a -> a != null && ORG_ID.equals(a.getOrganisationId())),
                eq(ORG_ID));
        }
    }

    @Nested
    class FindDashboardPage {

        private static final Instant VIEW_CREATED = Instant.parse("2026-07-21T00:30:00.456Z");

        @Test
        void findDashboardPage_shouldReturnEmptyPage() throws Exception {
            // Given
            when(notificationService.findDashboardPage(eq(1), isNull(), isNull(), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(Collections.emptyList(), 1, 25, 0, 0, 0));

            // When & Then
            mockMvc.perform(get("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.numberOfElements").value(0))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
        }

        @Test
        void findDashboardPage_shouldReturnPageOfNotifications() throws Exception {
            // Given
            NotificationView notification1 = testView(REF_1, NotificationStatus.DRAFT,
                Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-GB-001").build(),
                List.of(Commodity.builder().name("Live cattle").build()),
                consignors().getFirst(),
                Transport.builder().transporter(transporters().getFirst()).build());

            NotificationView notification2 = testView(REF_2, NotificationStatus.SUBMITTED,
                Origin.builder().countryCode("FR").requiresRegionCode("false").internalReference("REF-FR-002").build(),
                List.of(Commodity.builder().name("Live sheep").build()),
                consignors().getLast(),
                Transport.builder().transporter(transporters().getLast()).build());

            when(notificationService.findDashboardPage(eq(1), isNull(), isNull(), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(List.of(notification1, notification2), 1, 25, 2, 2,
                    1));

            // When & Then
            mockMvc.perform(get("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.content[0].status").value("DRAFT"))
                .andExpect(jsonPath("$.content[0].origin.countryCode").value("GB"))
                .andExpect(jsonPath("$.content[0].commodities[0].name").value("Live cattle"))
                .andExpect(jsonPath("$.content[0].created").value("2026-07-21T00:30:00.456Z"))
                .andExpect(jsonPath("$.content[1].referenceNumber").value(REF_2))
                .andExpect(jsonPath("$.content[1].status").value("SUBMITTED"))
                .andExpect(jsonPath("$.content[1].origin.countryCode").value("FR"))
                .andExpect(jsonPath("$.content[1].commodities[0].name").value("Live sheep"))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(1));
        }

        private NotificationView testView(String ref, NotificationStatus status, Origin origin,
                List<Commodity> commodities, ConsignmentParty consignor, Transport transport) {
            return new NotificationViewData(
                ref, 0L, status, VIEW_CREATED, origin, commodities, consignor, null, transport);
        }

        @Test
        void findDashboardPage_shouldPassPageParam() throws Exception {
            // Given
            when(notificationService.findDashboardPage(eq(2), isNull(), isNull(), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(Collections.emptyList(), 2, 25, 0, 120, 3));

            // When & Then
            mockMvc.perform(get("/notifications")
                    .param("page", "2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.totalElements").value(120))
                .andExpect(jsonPath("$.totalPages").value(3));
        }

        @Test
        void findDashboardPage_shouldPassSortParam() throws Exception {
            when(notificationService.findDashboardPage(eq(1), eq("createdAt,desc"), isNull(), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(Collections.emptyList(), 1, 25, 0, 0, 0));

            mockMvc.perform(get("/notifications")
                    .param("sort", "createdAt,desc")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).findDashboardPage(1, "createdAt,desc", null, null, ORG_ID);
        }

        @Test
        void findDashboardPage_shouldPassReferenceNumberParam() throws Exception {
            when(notificationService.findDashboardPage(eq(1), isNull(), eq(REF_1), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(Collections.emptyList(), 1, 25, 0, 0, 0));

            mockMvc.perform(get("/notifications")
                    .param("referenceNumber", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).findDashboardPage(1, null, REF_1, null, ORG_ID);
        }

        @Test
        void findDashboardPage_shouldPassInvalidReferenceNumberToService() throws Exception {
            when(notificationService.findDashboardPage(eq(1), isNull(), eq("invalid-ref"), isNull(), eq(ORG_ID))).thenReturn(
                new NotificationPageResponse(Collections.emptyList(), 1, 25, 0, 0, 0));

            mockMvc.perform(get("/notifications")
                    .param("referenceNumber", "invalid-ref")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).findDashboardPage(1, null, "invalid-ref", null, ORG_ID);
        }
    }

    @Nested
    class FindFulfilments {

        @Test
        void findFulfilments_shouldReturn200WithTheFulfilmentsView() throws Exception {
            // Given
            NotificationFulfilmentsView view = NotificationFulfilmentsView.builder()
                .referenceNumber(REF_1)
                .concurrencyToken(0L)
                .status(NotificationStatus.SUBMITTED)
                .created(Instant.parse("2026-07-21T06:42:17.123Z"))
                .submittedAt(Instant.parse("2026-07-21T14:09:05Z"))
                .fulfilments(java.util.List.of(new org.bson.Document("obligationId", "abc")))
                .answersDifferFromSubmitted(true)
                .build();
            when(notificationService.findFulfilmentsView(eq(REF_1), eq(ORG_ID))).thenReturn(view);

            // When / Then
            mockMvc.perform(get("/notifications/{referenceNumber}/fulfilments", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.created").value("2026-07-21T06:42:17.123Z"))
                .andExpect(jsonPath("$.submittedAt").value("2026-07-21T14:09:05Z"))
                .andExpect(jsonPath("$.fulfilments[0].obligationId").value("abc"))
                .andExpect(jsonPath("$.answersDifferFromSubmitted").value(true));
        }

        @Test
        void findFulfilments_shouldReturn404_whenReferenceNumberUnknown() throws Exception {
            // Given
            when(notificationService.findFulfilmentsView(eq(NONEXISTENT_REF), eq(ORG_ID)))
                .thenThrow(new NotFoundException(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));

            // When / Then
            mockMvc.perform(get("/notifications/{referenceNumber}/fulfilments", NONEXISTENT_REF)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));
        }
    }

    @Nested
    class SoftDelete {

        @Test
        void softDelete_shouldReturn200WithDeletedNotification() throws Exception {
            // Given
            NotificationAggregate deleted = new NotificationAggregate();
            deleted.setId("notif-id-001");
            deleted.setReferenceNumber(REF_1);
            deleted.setStatus(NotificationStatus.DELETED);

            when(notificationService.softDeleteNotification(eq(REF_1), any(), any(), anyString())).thenReturn(deleted);

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceNumber").value(REF_1))
                .andExpect(jsonPath("$.status").value("DELETED"));
        }

        @Test
        void softDelete_shouldReturn404_whenReferenceNumberUnknown() throws Exception {
            // Given
            when(notificationService.softDeleteNotification(eq(NONEXISTENT_REF), any(), any(), anyString()))
                .thenThrow(new NotFoundException(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", NONEXISTENT_REF)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot find notification with reference number: " + NONEXISTENT_REF));
        }

        @Test
        void softDelete_shouldReturn400_whenNotificationNotInDeletableState() throws Exception {
            // Given
            when(notificationService.softDeleteNotification(eq(REF_1), any(), any(), anyString()))
                .thenThrow(new BadRequestException("Cannot delete notification with status: DELETED"));

            // When & Then
            mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot delete notification with status: DELETED"));
        }

        @Test
        void softDelete_shouldPassTraceIdAsCorrelationId() throws Exception {
            NotificationAggregate deleted = new NotificationAggregate();
            deleted.setReferenceNumber(REF_1);
            deleted.setStatus(NotificationStatus.DELETED);
            when(notificationService.softDeleteNotification(eq(REF_1), eq("trace-delete-001"), eq(null), eq(ORG_ID)))
                .thenReturn(deleted);

            mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", REF_1)
                    .header(traceIdHeader,"trace-delete-001")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID))
                .andExpect(status().isOk());

            verify(notificationService).softDeleteNotification(REF_1, "trace-delete-001", null, ORG_ID);
        }

        @Test
        void softDelete_shouldPassActorToService_whenActorBodyProvided() throws Exception {
            NotificationAggregate deleted = new NotificationAggregate();
            deleted.setReferenceNumber(REF_1);
            deleted.setStatus(NotificationStatus.DELETED);
            when(notificationService.softDeleteNotification(eq(REF_1), any(), any(), anyString()))
                .thenReturn(deleted);

            String actorBody = """
                {
                    "id": "contact-guid-001",
                    "source": "dynamics-contact",
                    "userType": "B2C",
                    "displayName": "Jane Farmer",
                    "organisationId": "org-001"
                }
                """;

            mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ORGANISATION_ID_HEADER, ORG_ID)
                    .content(actorBody))
                .andExpect(status().isOk());

            verify(notificationService).softDeleteNotification(
                eq(REF_1), anyString(),
                argThat(a -> a != null && ORG_ID.equals(a.getOrganisationId())),
                eq(ORG_ID));
        }

        @Test
        void softDelete_shouldLogTheActorIdAsUserId_whenTheActorCarriesOne() {
            List<ILoggingEvent> lines = softDeleteLinesWithActor("{\"id\": \"contact-guid-001\"}");

            assertOneLineWithFields(
                lines,
                Level.INFO,
                "Notification soft delete requested",
                Map.of("event.reference", REF_1, "user.id", "contact-guid-001"));
        }

        @Test
        void softDelete_shouldLogNoUserId_whenTheActorCarriesNoId() {
            List<ILoggingEvent> lines = softDeleteLinesWithActor("{\"displayName\": \"Jane Farmer\"}");

            assertOneLineWithFields(
                lines,
                Level.INFO,
                "Notification soft delete requested",
                Map.of("event.reference", REF_1));
        }

        private List<ILoggingEvent> softDeleteLinesWithActor(String actorBody) {
            NotificationAggregate deleted = new NotificationAggregate();
            deleted.setReferenceNumber(REF_1);
            when(notificationService.softDeleteNotification(eq(REF_1), any(), any(), anyString()))
                .thenReturn(deleted);

            return loggedBy(NotificationController.class, () ->
                mockMvc.perform(post("/notifications/{referenceNumber}/soft-delete", REF_1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(ORGANISATION_ID_HEADER, ORG_ID)
                        .content(actorBody))
                    .andExpect(status().isOk()));
        }
    }

    @Nested
    class TraderWriteRequestedLines {

        private static final String ACTOR = "{\"id\": \"contact-guid-001\"}";
        private static final String BODY_WITH_ACTOR =
            "{\"notification\": {\"referenceNumber\": \"" + REF_1 + "\"}, \"actor\": " + ACTOR + "}";

        @ParameterizedTest
        @MethodSource("traderWriteRoutesCarryingAnActor")
        void traderWriteRoute_shouldLogTheActorsIdAsUserId(
            MockHttpServletRequestBuilder request, String message, Map<String, Object> otherFields) {
            List<ILoggingEvent> lines = loggedBy(NotificationController.class, () ->
                mockMvc.perform(request.header(ORGANISATION_ID_HEADER, ORG_ID))
                    .andExpect(status().isOk()));

            Map<String, Object> expectedFields = new LinkedHashMap<>(otherFields);
            expectedFields.put("user.id", "contact-guid-001");
            assertOneLineWithFields(lines, Level.INFO, message, expectedFields);
        }

        static Stream<Arguments> traderWriteRoutesCarryingAnActor() {
            Map<String, Object> reference = Map.of("event.reference", REF_1);
            Map<String, Object> referenceAndToken =
                Map.of("event.reference", REF_1, "tenant.message", "expectedConcurrencyToken 3");
            return Stream.of(
                Arguments.of(post("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(BODY_WITH_ACTOR), "Notification save requested", reference),
                Arguments.of(put("/notifications/{referenceNumber}", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(BODY_WITH_ACTOR), "Notification replace requested", reference),
                Arguments.of(post("/notifications/{referenceNumber}/copy", REF_1)
                    .queryParam("concurrencyToken", "3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(ACTOR), "Notification copy requested", referenceAndToken),
                Arguments.of(post("/notifications/{referenceNumber}/submit", REF_1)
                    .queryParam("concurrencyToken", "3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(ACTOR), "Notification submit requested", referenceAndToken),
                Arguments.of(post("/notifications/{referenceNumber}/amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(ACTOR), "Notification amend requested", reference),
                Arguments.of(post("/notifications/{referenceNumber}/cancel-amend", REF_1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(ACTOR), "Notification amendment cancel requested", reference));
        }
    }

    @Nested
    class TraderOrganisationHeader {

        @ParameterizedTest
        @ValueSource(strings = {
            "/notifications",
            "/notifications/" + REF_1 + "/fulfilments"
        })
        void shouldReturn400_whenOrganisationHeaderMissing(String path) throws Exception {
            mockMvc.perform(get(path))
                .andExpect(status().isBadRequest());

            verifyNoInteractions(notificationService);
        }

        @Test
        void shouldReturn400_whenOrganisationHeaderMissingOnSubmit() throws Exception {
            mockMvc.perform(post("/notifications/{referenceNumber}/submit", REF_1)
                    .param("concurrencyToken", "0"))
                .andExpect(status().isBadRequest());

            verifyNoInteractions(notificationService);
        }

        @Test
        void shouldReturn400_whenOrganisationHeaderBlank() throws Exception {
            mockMvc.perform(get("/notifications")
                    .header(ORGANISATION_ID_HEADER, "   "))
                .andExpect(status().isBadRequest());

            verifyNoInteractions(notificationService);
        }

        @Test
        void shouldLogOneRefusal_whenOrganisationHeaderMissing() {
            List<ILoggingEvent> lines = loggedBy(TraderOrganisationHeaderFilter.class, () ->
                mockMvc.perform(post("/notifications/{referenceNumber}/copy", REF_1)
                        .queryParam("concurrencyToken", "0"))
                    .andExpect(status().isBadRequest()));

            assertOneLineWithFields(
                lines,
                Level.WARN,
                "Refused request",
                Map.of("event.reason", "organisation-header-missing"));
        }
    }
}
