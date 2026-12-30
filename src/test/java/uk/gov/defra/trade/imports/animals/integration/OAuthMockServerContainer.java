package uk.gov.defra.trade.imports.animals.integration;

import org.testcontainers.containers.GenericContainer;
import uk.gov.defra.trade.imports.animals.testsupport.ContainerImages;

class OAuthMockServerContainer extends GenericContainer<OAuthMockServerContainer> {

    OAuthMockServerContainer() {
        super(ContainerImages.named("mock-oauth2-server"));
        withExposedPorts(8080);
    }
}
