package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.Runtime.Version;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http2.HttpVersionPolicy;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class HttpClientPairTest {

    private static final String CLIENT_GROUP = "org.apache.httpcomponents.client5";
    private static final String CORE_GROUP = "org.apache.httpcomponents.core5";

    static Arguments[] coreModules() {
        return new Arguments[] {
            Arguments.of("httpcore5", HttpRequest.class),
            Arguments.of("httpcore5-h2", HttpVersionPolicy.class)
        };
    }

    @ParameterizedTest
    @MethodSource("coreModules")
    void resolvedCoreModule_isAtLeastTheVersionHttpclient5WasBuiltAgainst(
        String coreArtifactId, Class<?> classInCoreModule) throws IOException {
        String clientVersion = resolvedVersion(HttpClients.class, CLIENT_GROUP, "httpclient5");
        Version builtAgainst = Version.parse(coreVersionHttpclient5WasBuiltAgainst(coreArtifactId));
        Version resolved = Version.parse(resolvedVersion(classInCoreModule, CORE_GROUP, coreArtifactId));

        assertThat(resolved)
            .as("%s %s on the classpath, but httpclient5 %s was built against %s",
                coreArtifactId, resolved, clientVersion, builtAgainst)
            .isGreaterThanOrEqualTo(builtAgainst);
    }

    private static String coreVersionHttpclient5WasBuiltAgainst(String coreArtifactId) throws IOException {
        String dependencies = readFromJarOf(HttpClients.class, "META-INF/DEPENDENCIES");
        Matcher match = Pattern.compile(Pattern.quote(CORE_GROUP + ":" + coreArtifactId + ":jar:") + "(\\S+)")
            .matcher(dependencies);
        assertThat(match.find())
            .as("httpclient5's META-INF/DEPENDENCIES names %s", coreArtifactId)
            .isTrue();
        return match.group(1);
    }

    private static String resolvedVersion(Class<?> classInModule, String groupId, String artifactId)
        throws IOException {
        Properties pom = new Properties();
        pom.load(new StringReader(readFromJarOf(
            classInModule, "META-INF/maven/" + groupId + "/" + artifactId + "/pom.properties")));
        return pom.getProperty("version");
    }

    private static String readFromJarOf(Class<?> classInJar, String entry) throws IOException {
        String jar = classInJar.getProtectionDomain().getCodeSource().getLocation().toExternalForm();
        try (InputStream in = URI.create("jar:" + jar + "!/" + entry).toURL().openStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
