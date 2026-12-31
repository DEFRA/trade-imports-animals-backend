# Design notes

Why the code is shaped the way it is. Code states what it does; this file holds the reasons.

## Dates and timestamps in MongoDB

- Moments (`created`, `updated`, `submittedAt`, `expireAt`, the audit `timestamp`) are `Instant`. An `Instant` decodes without a zone, so a change of JVM zone between the writer and the reader cannot shift it.
- Calendar dates (`arrivalDate`, `exitDate`, a document's `dateOfIssue`) are `LocalDate`, stored by `LocalDateStringConverters` as `YYYY-MM-DD` strings. MongoDB has no date-only type, and Spring Data's built-in converter stores a `LocalDate` as a moment in the JVM zone, so under `Europe/London` in summer `2026-07-21` was stored as `2026-07-20T23:00:00Z`.
- `YYYY-MM-DD` strings sort in date order, so sorts and range queries still work.
- The string-to-`LocalDate` reader runs only where the target property is a `LocalDate`. Date-shaped strings in `String` fields, `fulfilments` and outbox `data` stay strings.
- BSON dates hold milliseconds, so sub-millisecond digits on a stored `Instant` are dropped.
- JSON dates are ISO-8601 strings, Spring Boot's default, so the service sets nothing for them. Writing dates as timestamps would serialise an `Instant` as a decimal epoch and a `LocalDate` as a `[year, month, day]` array, which breaks the API contract silently. In Jackson 3 that setting is a `DateTimeFeature`, which Boot binds as `spring.jackson.datatype.datetime.write-dates-as-timestamps`. The `spring.jackson.serialization.write-dates-as-timestamps` key does not bind, and the application will not start with it.
- `spring.jackson.use-jackson2-defaults` keeps Jackson 2's reading and writing defaults for Boot's mapper: text after a JSON body is ignored and a missing primitive reads as its default. It is a precaution: no request body has a primitive field, and no test depends on it. Boot's mapper writes the outbox event JSON sent to SNS in declared field order with or without it. It turns off `detect-parameter-names`, which Spring Boot otherwise sets, so `application.yml` turns it back on. No class needs parameter names today either, so no test pins that setting.
- `PersistedTimestampZoneIT` asserts the raw BSON, not a repository round trip, because a round trip decodes in the zone that encoded it and hides any drift. It pins the JVM to `Europe/London`, because under UTC there is no drift to detect.
- The GBN-AG event emits `issueDateTime` with every sub-second digit, and emits an arrival date as UTC midnight of that date, never the JVM zone's midnight.
- The OpenAPI schema derives each date field's `format` from its Java type, so `format: date` tells a caller the value is a calendar date and `format: date-time` tells it the value is a moment. `OpenApiDateFormatTest` holds the two apart by resolving the schemas through the swagger model converters springdoc uses, which needs no running server.

## Request validation

- A date-only field rejects a value carrying a time or an offset with 400, rather than keeping the date part. Jackson's `LocalDateDeserializer` is lenient by default; `StrictLocalDateModule` makes it strict.
- `GlobalExceptionHandler` answers an unreadable body with 400 and a generic message. The parser message quotes the submitted value and names internal types, so it is logged, never returned.
- `GlobalExceptionHandler` handles `RuntimeException`, not every exception, so Spring still answers its own framework exceptions, such as 404 for an unknown path.

## Notification lifecycle

- `submitNotification` saves at the caller's `concurrencyToken`, so `@Version` refuses the save atomically when the notification changed after the caller read it.
- `amendNotification` stores deep copies of the notification and its fulfilments as the pre-amend snapshot, so `cancelAmendNotification` restores exactly what was submitted. A shared reference at any depth would let a later edit change the snapshot.
- The two snapshots are independent, and the notification snapshot keeps inline party details as they stood when the amendment started. Submitting or cancelling the amendment clears both.
- Each submission, first or from an amendment, records SUBMITTED and the submitted date. Nothing is stored about what is still owed.
- `submittedAt` is the latest submission: set when a DRAFT is submitted and refreshed when an AMEND is resubmitted. Starting an amendment leaves it unchanged, and cancelling one returns to SUBMITTED and keeps it.
- `fulfilments` is an opaque payload, stored as it arrives and never interpreted here.
- The fulfilments read loads only the fields `NotificationFulfilmentsView` carries, as an aggregate read with a field restriction, so it leaves out the server-only fields (`preAmendNotification`, `preAmendFulfilments`, `expireAt`) and does not load them.
- `answersDifferFromSubmitted` is always yes or no, and is stored on write rather than computed on read, because the fulfilments read does not load the pre-amend snapshot it would be computed from. It is false on a new notification, recalculated on every content save while the status is AMEND, and cleared when the amendment is resubmitted or cancelled. A record stored without it reads false, because the fulfilments read goes through the aggregate, whose field defaults to false.
- Only the `notification` content sub-object is compared with its snapshot, both through the same deep clone, so uploaded documents and the opaque fulfilments payload never count as a change. Putting an answer back reads as unchanged.
- Soft delete of an already DELETED notification returns it unchanged, so a repeated call after a lost response is harmless.
- `category` (live animals or germinal products) sits at the root of the record beside `status`, not in the `notification` content sub-object, so the amend "answers differ" check never compares it. It is written and read as the id of the frontend set that creates the notification (`live-animals`, `germinal-products`) and stored as the enum constant name. `NotificationCategory` owns the one mapping between the two, used by Jackson for the create body and by `NotificationCategoryConverter` for the list's `category` request parameter. An unknown value is a 400 on both.
- A species line stores its total gross weight as a `BigDecimal` in kilograms, so 24.50 keeps its two decimal places on a round trip. It is stored as a string. Spring Data MongoDB 5 hands a `BigDecimal` to the driver by default, which writes Decimal128, so `MongoConfig.mongoCustomConversions` sets `bigDecimal(STRING)` and documents written before and after the Spring Boot 4 move hold the same type. Spring Boot's own setting for this does nothing here, because the service builds its own `MongoCustomConversions`. `STRING` is deprecated in Spring Data 5, so moving to `DECIMAL128` is its own change.
- Create stores the category in the request and replace ignores it, so save, submit, amend and cancel amendment never change it. A copy builds its create from the source's stored category, so a copy of a germinal products notification is germinal products.
- A germinal products notification is stored in the same collection as a live animals one, with the category the frontend sends, and writes no outbox event at any step of its life (create, save, submit, amend, cancel amendment, copy, delete) until its own event is designed. A live animals notification and a record with no category write an outbox event at each of those steps. `NotificationCategory.writesOutboxEvents` owns which categories write events, and `NotificationService.appendOutboxEventWhereCategoryWritesOne` asks it and calls `outboxService.appendEvent`. A write that skips the event logs once at INFO with the reference number, the category and the event type not written. The outbox lock is still taken for a germinal write, because it also serialises concurrent writes to one notification. A germinal species line stores its quantity, total gross weight, donor name or ID, collection date, production date (both as `YYYY-MM-DD` strings) and identification number or mark, and each commodity stores its temperature; none of them is published.
- A record with no category counts as live animals. The fulfilments read returns that category, and the live animals list matches it. A create without a category stores none, because API clients other than the two frontend sets, such as the performance tests, post creates without one. Refusing them would break those callers, and stamping live animals would hide a frontend that forgot to send a category.
- The list returns only the requested category's notifications, and live animals when no category is requested. The reference number search filters by category too, so a germinal products reference typed into the live animals list finds nothing.

## Automatic expiry outside prod

Two independent safeguards keep expiry out of prod; both must fail before prod loses a notification:

- Stamping: `expireAt` is set at creation only when `NOTIFICATION_TTL_DAYS` is configured and `ENVIRONMENT` is not `prod`. The service logs once at startup whether stamping is on and, if it is off, which of the two conditions turned it off.
- Removal: `NotificationExpiryIndex` creates the Mongo TTL indexes on `expireAt` only when `NOTIFICATION_TTL_EXPIRY_ENABLED=true`, with no `matchIfMissing`, and refuses in prod.

Both default to off in `application.yml`, the values prod relies on; an environment opts in by setting them.

`expireAt` counts from `created`, so later edits do not extend it. An accompanying document takes its notification's `expireAt` when the document is first written. Once the TTL indexes exist, Mongo's TTL monitor runs every 60 seconds and removes records whose `expireAt` has passed, so a record usually goes soon after that moment. No exact time is guaranteed, and nor is a notification going in the same pass as its documents. With `NOTIFICATION_TTL_DAYS` set and the flag off, nothing creates the TTL indexes, so records carry an `expireAt` that nothing acts on, unless an earlier run with the flag on left the indexes in place: then Mongo still removes them. Removal writes no audit record and no outbox event, because it is not a user action.

Mongo never removes a record with no `expireAt`:

- A notification created while stamping was off, or before stamping existed, has none, and neither does a document of that notification.
- A document written before documents took an `expireAt` has none, even if its notification has one.
- A document first written after its notification has gone has none.

Nothing in this service clears these automatically. An orphaned document, one with no `expireAt` whose `notificationReferenceNumber` matches no notification, stays until someone deletes it, through `DELETE /document-uploads/{uploadId}` or in the database.

- The indexes are created at startup rather than with `@Indexed(expireAfter)`, because `auto-index-creation` would build an annotated index in every environment, prod included.
- Switching the flag back off does not drop the TTL indexes.

## Accompanying documents and cdp-uploader

The browser uploads straight to cdp-uploader, so the uploaded bytes never arrive here; the only time this service handles them is a download, which streams from S3. The frontend opens the upload session; the calls that reach here record that session, look it up again when the browser returns, claim its document once the user's answers are in, and receive the scan result.

- A session and a document are separate records in separate collections. The frontend opens a session every time it paints the upload page — a trader who loads it, reloads it or comes back to it opens several — so writing a document then would leave a notification holding a document per page view, with nothing to tell them apart from the real ones. A document is written by whichever of the claim and the scan callback arrives first, both of which mean a file genuinely exists. Both find the document by the session's `correlationId`, so the second to arrive adds to what the first wrote.
- A notification can hold several open sessions, because a trader may start a second document while the first is still being checked.
- Registering a session carries both the `uploadId` and the `correlationId`, because the callback body echoes back only the `correlationId` it was given at initiate time, and the callback URL is fixed inside the `/initiate` request — before cdp-uploader has assigned an `uploadId`. The caller that opened the session is the only party holding both, so it has to hand them over.
- Sessions expire 24 hours after they are created, which is how the ones nobody uploaded through are cleared out. Documents expire only as "Automatic expiry outside prod" sets out.
- The browser's return to the upload page looks a session up by notification and `correlationId` together, so the `correlationId` it carries cannot reach a session another notification opened. The scan callback has only the `correlationId`, which is why the unauthenticated-callback note below matters.
- `claimed` is the domain term for a document whose trader's details (document type, document reference and date of issue) have been supplied: `DocumentService.claimUpload` writes those details and sets it. It is the stored field name and the API field name.
- A document the scan callback created is unclaimed and has no details until the frontend claims it. `claimed` separates a document the user attached from an upload they walked away from, and only claimed documents reach a notification's events. Without it, a clean scan on an abandoned upload would ship on the next GBN-AG event as a document nobody attached. `claimed` was added without a backfill because the service was not live at the time, so the records a migration would have touched did not exist — that is a fact about the moment, not a rule about the pattern: a field added to an outbox filter after launch needs its own backfill.
- Claiming is repeatable: it replaces the details, so a repeated claim cannot produce a second document.
- Deleting a document also deletes its session, so a scan result arriving afterwards cannot bring the document back.
- A download reads a document's first file. The upload workflow gives each session one file, and nothing in this service enforces that.
- The scan-result callback is unauthenticated: anyone who can reach it with a known `correlationId` can post a result. The `correlationId` is minted by the frontend and travels in a browser-visible return URL (`?upload=<uuid>`), so the `correlationId` is user-supplied and has to be treated as such. Add a shared secret or HMAC check when cdp-uploader supports callback authentication.
- The callback path variable is always the literal `pending` set when the session is opened. The document is found by `metadata.correlationId` in the payload, so a result for one of a notification's open sessions reaches only that session's document.
- A scan result fails closed: a missing or non-zero `numberOfRejectedFiles` records the document as `REJECTED`, so a file is never accepted because cdp-uploader omitted the field.
- cdp-uploader owns the callback body's shape and echoes back every field the browser submitted, including ones this service has no use for, so the body is read leniently: the `form` section keeps only the values carrying a `fileId`, and a file entry tolerates fields this service does not know. An object-shaped `form` value without a `fileId` is not a file entry; it is dropped with a warning that carries the field name in `tenant.message`, because a document saved with no files can still finish as `COMPLETE` and support needs something to search on.
- A download streams the file through this service's response. If S3 fails mid-stream after the headers are sent, the client gets a 200 with a truncated body; a failure before the first byte is still a 500.

## Metrics and dependency calls

- Every metric is a Micrometer meter, and `EmfMeterRegistry` publishes them to CloudWatch as Embedded Metric Format once a minute (`aws.emf.step`). `management.metrics.enable` is the allowlist: a meter whose name is not on it is a no-op.
- The service's dependencies are MongoDB, S3 (reading a document for download) and SNS (publishing outbox events). MongoDB and SNS calls are timed at the transport, not in the calling class: a MongoDB `CommandListener` (`MongoCallRecorder`) for every command, and an AWS SDK `ExecutionInterceptor` (`AwsCallRecorder`) on the SNS client. S3 is the exception: `S3DocumentService` times its `get-object` call itself, because a download streams the object's body to the client after the SDK call returns, so the interceptor would see only the time to the first byte. It sums the time spent in `getObject` and in each read of the body, and leaves out the time spent writing to the client, so a slow client does not read as a slow S3. A client that stops reading part way is not an S3 failure: the call is recorded as a success and the hang-up is logged on its own line. Each call is published as `external.call.duration` and `external.call.failure`, tagged `dependency` and `operation`, and logged as one line under the fixed message `External call succeeded` or `External call failed`, or, when no start time was recorded, `External call failure with no start time recorded`, with no duration recorded or logged. Each line carries nested `event.*` fields, which `EcsEventEncoder` writes so CDP's OpenSearch keeps them.
- A MongoDB command counts as a failed call when it errors with anything but a duplicate key, or when its reply reports a `writeConcernError` or a write error other than a duplicate key. The driver reports a duplicate key in one of two ways: as the command's error (a `MongoServerException` on the `CommandFailedEvent`) or in the reply's `writeErrors`. Both are recorded as a success, because a duplicate key is an outcome the service expects and handles (a 409 for a session already registered, a retry with a new reference number): counting it would raise `external.call.failure` while the database is healthy. A `writeConcernError` is always a failure, because the write was not acknowledged as durable.
- `external.dependency.available` for MongoDB comes from the driver's server checks, which run every 10 seconds whether or not the service makes a call. For S3 and SNS it is the outcome of the last call, so it reads nothing until the first call after start-up, and one failure holds it at 0 until the next success. Alert on `external.call.failure` for those two, not on availability.
- `/health` does not check any dependency. CDP restarts a task whose health check fails, so a dependency outage there would restart every task.

## Build

- `spring-boot-devtools` gives hot reload in the workspace's docker-compose dev stack (the `dev-run` stage). It is `optional`, so it never reaches a project that depends on this one, and Spring Boot's `repackage` leaves it out of the production jar.
- Surefire and Failsafe both run tests with `@{argLine} -javaagent:${org.mockito:mockito-core:jar}`. The `@{argLine}` late-binds JaCoCo's `-javaagent`, which `prepare-agent` sets after the plugin configuration is read. The `dependency-paths` execution of `dependency:properties` sets the Mockito jar's path, so Mockito loads as an agent at start-up instead of attaching itself, which a future JDK will refuse.

### Toolchain

- The Maven wrapper (`mvnw`, `.mvn/wrapper/maven-wrapper.properties`) is the Maven every build runs: CI, the Dockerfile, `docker/dev-run.sh` and the commands in `README.md`. `distributionSha256Sum` is the SHA-256 of the Maven zip `distributionUrl` names, so the wrapper refuses a download that differs. Dependabot's `maven` ecosystem reads only `pom.xml`, so nothing moves the wrapper yet: a Maven upgrade changes `distributionUrl` and `distributionSha256Sum` together, by hand, with `./mvnw wrapper:wrapper -Dmaven=<version> -Dtype=only-script` and the new checksum. The `build-tools` Enforcer execution refuses a Maven older than 3.9.0 and a JDK older than `<java.version>`.
- The Java major is written in three places that cannot read each other: `.java-version`, which CI's `setup-java` and local version managers read; `<java.version>` in `pom.xml`, which Spring Boot turns into the compiler's `release`; and the `amazoncorretto` tag in the Dockerfile, because the CDP build action passes no build arguments. `JavaVersionPinsTest` fails when they name different majors.
- Every Dockerfile stage starts `FROM corretto`, a stage named once from a full `amazoncorretto` tag such as `25.0.5-alpine3.24`. Dependabot's `docker` ecosystem reads only a `FROM` line with a literal tag, so the tag cannot sit in an `ARG`.

### Dependencies

- The service runs on Spring Boot 4.1. Boot manages Jackson 3 (`tools.jackson`), Tomcat 11, Netty 4.2 and Testcontainers 2, and the pom overrides none of them. Netty arrives through the AWS SDK's `netty-nio-client` at run time and through `spring-boot-starter-webflux` in tests.
- `maven-dependency-plugin.version` sets 3.11.0, newer than the 3.10.0 Spring Boot 4.1 manages. The plugin element names the property in its `<version>`, so Dependabot sees it and moves it.
- Each version family takes its version from one property: `amazon.awssdk.version` for the AWS SDK BOM, `shedlock.version`, `mapstruct.version` and `lombok.version`.
- `spring-retry` carries its own version, because Spring Boot 4 no longer manages it. `CommitRetryingMongoTransactionManager` and the transaction retry advice use it.
- Jackson 2 (`com.fasterxml.jackson`) is still on the compile classpath, through `aws-embedded-metrics` and springdoc, so an old import compiles and silently bypasses Boot's mapper settings. The `noJackson2DataBinding` Checkstyle rule refuses imports from `com.fasterxml.jackson.databind` and `com.fasterxml.jackson.core`. `com.fasterxml.jackson.annotation` is the package Jackson 3 reads too, so it stays allowed. `CapturingEmfEnvironment` is exempt, because the metrics library's `serialize()` still throws Jackson 2's exception.
- `src/lombok.config` sets `lombok.jacksonized.jacksonVersion += 3`, so `@Jacksonized` builders carry Jackson 3's `@JsonPOJOBuilder`. Without it Jackson 3 cannot build `SaveNotificationDto` or `ActorRequest` and saves answer 500. The file sits under `src` because the Dockerfile copies `src` but not the repository root, and builds with `-DskipTests`: a file at the root would pass `verify` and ship a broken image.
- `Actor`, `StatusChange` and `OutboxEventMetadata` are `@Jacksonized`, so Jackson 3 builds them through their builders when outbox events are read back from JSON. Jackson 3 finds no creator on a Lombok `@Value @Builder` class, whose all-arguments constructor is package-private.
- Publish submits the resolved Maven tree to GitHub's dependency graph, so Dependabot alerts cover transitive dependencies.

### Test container images

- Each image an integration test starts is named once, in `src/test/resources/containers/<name>.Dockerfile`, a single `FROM` line Dependabot's `docker` ecosystem moves. Tests read it with `ContainerImages.named("<name>")`, and the `containerImageFromDockerfile` Checkstyle rules refuse an image written in Java: a string passed to a container's constructor, `DockerImageName.parse` or `RemoteDockerImage`, and any string shaped like `owner/name:tag`, `owner/name@sha256:…` or `name:latest`, wherever it is. A bare official image such as `"mongo:7.0"` is not caught by shape, because `host:port` strings look the same. `ContainerImagesTest` fails on a missing tag, on `latest`, and on a tag that is only a major or a major and minor, such as `7.0`, because the image behind it changes with each patch release.
- Floci runs the version the workspace stack pins in `docker/stack/infrastructure.compose.yml`, so the tests and the stack agree on AWS behaviour. Mongo runs the release the stack's `mongo:7.0` pointed at when it was pinned. cdp-uploader runs the release `latest` pointed at when it was pinned. `AwsThroughCdpProxyIT` waits for Squid's port to listen rather than for a log line, so a Squid tag bump needs no change to the test.

## Integration test profile

- Metrics are not published to CloudWatch (`aws.emf.enabled` is false), because tests have no CloudWatch agent. `EmfMeterRegistryIT` turns publishing on and writes the EMF documents to the console.
- `notification.submit.lock-at-least-for` is `0ms`, so a rapid re-submission in a test can acquire the lock.
- `logging.config` names `logback-integration-test.xml`, so the integration tests log through the production ECS console appender that `EcsLoggingIT` and `ExternalCallRecorderIT` read, and through a file appender that writes `target/ecs-logs/integration.log`. Spring Boot would otherwise prefer `logback-test.xml`, which is there for unit tests and for Testcontainers start-up before a Spring context exists: plain text at INFO on the console, with docker-java at WARN, and an ECS file appender that writes `target/ecs-logs/${ecs.log.name}.log`. Surefire sets that name to `unit` and failsafe to `integration`, so the Testcontainers start-up lines of an integration run land in `integration.log`. The `.github/scripts` check reads both files and fails the `Log check` job when CDP's log pipeline would drop a field from, or reject, a line. `EcsEventEncoderTest`'s own lines are kept out of `unit.log` because they are malformed on purpose and would fail the pipeline check.

## Default profile test

- `DefaultProfileIT` boots the service with no Spring profile, configured only through the variable names CDP sets (`MONGO_URI`, `TRUSTSTORE_CDP_ROOT_CA`, and those in the service's cdp-app-config file), so `application.yml` is what it reads, as on CDP. Every other integration test runs on the `integration-test` profile, which turns Mongo TLS off.
- Its Mongo requires TLS, with a certificate for `localhost` that `LocalhostTlsCertificate` makes with the JDK's `keytool` at test time, so no private key is kept in the repo. The certificate reaches the service as `TRUSTSTORE_CDP_ROOT_CA`, Base64-encoded PEM, as CDP passes its root certificate, so a Mongo client that stopped trusting `TrustStoreConfiguration`'s context fails the test.
- It sets `logging.config` to `logback-integration-test.xml`, as the `integration-test` profile does. Spring Boot configures Logback once for the whole test JVM, from whichever context starts first and until that context closes, so a context on another logging configuration changes the console format the other integration tests read.
- It sets `AWS_EMF_ENVIRONMENT` to `Local`, the EMF environment `EmfMeterRegistryIT` writes to. The EMF library resolves its environment once per JVM and keeps it, so a context that left it to be detected would send every later test's metrics to an agent that is not there.

## Document upload integration tests

- `DocumentControllerIT` runs the upload, scan and callback round trip against a real cdp-uploader container, with Redis, and Floci emulating S3 and SQS. The test posts a file to cdp-uploader, which stores it in the quarantine bucket; an S3 notification on SQS triggers cdp-uploader's mock virus scanner, which publishes a result; cdp-uploader then promotes a clean file to the documents bucket or marks it rejected, and posts the scan-result callback to this service.
- The scanner is cdp-uploader's mock: it matches the upload's file name against `MOCK_VIRUS_REGEX` (default `.*virus.*`), so `virus.pdf` comes back infected and any other name clean. The scan itself is not real; the round trip and the callback are.
- `DocumentScanCallbackIT` posts callback bodies straight to this service, for shapes cdp-uploader never sends, such as a missing `correlationId` or mixed file results. It tests this service's routing, parsing and error mapping, so it has no need of cdp-uploader.
- The list test also reads the response as raw JSON, because the typed read accepts any shape Jackson can decode and would not pin the wire format.
- The date-of-issue test reads the raw Mongo document, because a repository round trip passes whether the field is stored as a string or as a BSON date.

## Local AWS credentials

`AwsConfig` uses static credentials whenever `APP_AWS_ENDPOINT_OVERRIDE` and both `app.aws.access-key-id` and `app.aws.secret-access-key` are set, and nothing checks which environment it runs in. They are for local development against a stand-in such as Floci; never set real credentials in them.

## AWS HTTP client

`AwsConfig` sets `Apache5HttpClient` on the S3 and SNS client builders, so the SDK never picks an HTTP client by classpath discovery and the tests run the client production runs. The pom declares `apache5-client`, versioned by the SDK BOM, and nothing else from Apache HttpComponents: `httpclient5`, `httpcore5` and `httpcore5-h2` come in through `apache5-client` at the versions the Spring Boot parent manages. Do not pin one of them, or declare `httpclient5` at `test` scope, which would strip it from the jar.

The SDK is built against `httpclient5` 5.6.4 and `httpcore5` 5.4.3, and Spring Boot 4.1 manages them at 5.6.5 and 5.4.4. The service runs on Boot's pair because `AwsThroughCdpProxyIT` proves the SDK works on it on the path CDP takes. If a Boot or SDK bump turns that test red, override Boot's `httpclient5.version` and `httpcore5.version` properties together, to the pair the SDK release names.

Three checks go red on a broken pair:

- `HttpClientPairTest` reads the `httpcore5` version the `httpclient5` on the classpath was built against, from its `META-INF/DEPENDENCIES`, and fails when the `httpcore5` or `httpcore5-h2` on the classpath is older. That catches a lone override of one of Boot's properties, which every path in the tree then agrees on.
- The `dependency-convergence` Maven Enforcer execution fails `mvn verify` when one HttpComponents, AWS SDK, Jackson 2, Jackson 3 or ShedLock artifact resolves to two versions in the tree, such as a hand-pinned `httpclient5` beside the one `apache5-client` brings. It does not see a lone property override, which is why the test above exists.
- `AwsThroughCdpProxyIT` calls the application's S3 and SNS clients over HTTPS to Floci through a Squid proxy, the path CDP takes, and checks Squid's access log for the CONNECT tunnel to Floci. A pair the SDK cannot run on, such as `httpclient5` 5.7 on `httpcore5` 5.4.4, fails it with `NoSuchFieldError`, though it passes every plain-HTTP test. A client that skips the proxy fails it too. That is why this test makes the full TLS round trip through the tunnel rather than only checking that Squid sees the call: the broken pair shows only once TLS runs over the proxy, and the pair is this service's because it runs the SDK on the `httpclient5` and `httpcore5` Spring Boot manages. Squid's `read_timeout` is 2 seconds there, so an idle pooled tunnel closes and is logged while the test waits.

`AwsThroughCdpProxyIT` trusts Floci's CA by setting the JVM trust-store properties while its class runs, and clears them after it, because the application's clients take their trust from those properties. The JVM's default `SSLContext` is built once, from whatever trust store is set when something first asks for it. If that happens while Floci's store is set, every later test class in the same Failsafe fork that relies on the default `SSLContext` trusts only Floci. A test that needs public CAs and fails only after this class has run is that, not a flaky test.

## Outbound proxy

On CDP all egress except the database goes through the platform proxy named by `HTTP_PROXY`. `ProxyConfig` parses it once, and each HTTP client builder sets the proxy on itself: `AwsConfig` gives `Apache5HttpClient` its `ProxyConfiguration`, and `RestClientConfig` gives the JDK `HttpClient` its `ProxySelector`. Nothing sets the JVM proxy properties or the default `ProxySelector`, and the AWS client ignores both and the proxy environment variables, so a client built without the proxy goes direct and `AwsThroughCdpProxyIT` fails. The proxy routes internal `*.cdp-int.defra.cloud` URLs itself, so no client needs a bypass list. An `HTTP_PROXY` that is set but is not `http://host:port` fails startup, with any credentials in the message replaced by `***`: a service that went direct would time out on every call instead.

`RestClientConfig` keeps a single `RestClient.Builder` bean that nothing in this service injects. It is retained because it is the only place the CDP trust store and the `x-cdp-request-id` interceptor are wired together, and because deleting it would orphan `TraceIdPropagationInterceptor` and its test as well. The `RestTemplate` beans beside it went when the cdp-uploader client did: nothing injected them, and `RestTemplate` is not for new code. The next outbound HTTP client injects the builder; it should not re-wire the trust store itself.

## Outbox writes

The transactional outbox and its SNS relay (the `outbox` block in `application.yml`) carry out ADR-EUDP-001.

- `appendEvent` reads the claimed, scan-complete documents itself rather than taking them from its caller, so the documents an event lists are the ones committed with it. The outbox lock is held across the append, so a claim or a scan result landing alongside a submit either joins that event or waits for the next one. The `@Transactional` public methods of `NotificationService` (`replace`, `submitNotification`, `amendNotification`, `cancelAmendNotification`, `copyNotification`, `softDeleteNotification`) wrap the lock and the append.
- A request without the tracing header gets a generated correlation id at the outbox write, so every stored event carries one and tracing still works.
- The SNS message attributes omit any attribute whose value is null or blank, because SNS refuses an empty `String` attribute. The poller and the replay share that rule through `OutboxPublishService`.
- A replay that fails to publish an event stops at that event, records one failed replay in the audit trail and answers with an error, so the admin page shows its replay error.
- `TransientTransactionRetryInterceptorTest` drives the interceptor through a real `ProxyFactory` proxy rather than a stubbed invocation, so each retry goes through the same `MethodInvocation` plumbing it meets in the application context.
- `SUBMISSION_EVENT_WIRE_VALUES` is derived from `OutboxEventType.SUBMISSION_EVENTS` rather than listed again, so the set the version count queries on cannot drift from the set the enum declares.
- `CommitRetryingMongoTransactionManager` re-commits a transaction whose commit result is unknown, within the window it is configured with. Its unit test sizes that window in whole seconds rather than tens of milliseconds, so one scheduling stall on a loaded machine cannot exhaust the window before the first retry.
- `versionId` is absent on created, edited and deleted events because the schema mints `V1` on first submission. A notification edited before it has ever been submitted would otherwise emit `versionId` `"0"`, a value the schema's semantics never produce.
- The submission count is an integer the whole way through `appendEvent` and the GBN-AG mapper chain, and becomes a string in `ExchangedDocument.from`, the one boundary that is the wire: the contract types the field as a string, following UN/CEFACT's own typing of `unece:versionId`.
- Every event names the release of trade-imports-schemas it conforms to. `outbox.schemas.release-tag` is the one place that release is named, so adopting a later one, or pointing an environment at a prerelease tag, changes one configured value; `OutboxConfig.Schemas` builds the raw-content URL from it and `OutboxEventType` carries only each event's schema file name.

## GBN-AG event mapping

Each party's email and telephone map to one `definedContact`. With neither, `definedContact` is null rather than an empty list. `personName` is never set: the address book holds an organisation or address name, already mapped to the party name, and no contact person.

Only `ExchangedDocument`, `ReferencedDocument`, `TradeCountry` and `TradeCountrySubDivision` leave absent fields out of the event JSON; every other record writes them as null, including `personName` on each `definedContact`. The gateway leaves nulls out of the PIMS payloads it builds, so PIMS never receives them.

Document type codes follow `schemas/codelists/gbn-ag-document-types.json` in trade-imports-schemas, for the transport document on a movement leg as well as for an accompanying document, and both carry that list's `urlId`. The leg's code is inferred from the means of transport, since the journey collects only the document's reference.

The `PURPOSE`, `INTERNAL_MARKET_PURPOSE` and `GOODS_CERTIFIED_AS` clauses carry CAPITAL_CASE codes from `gbn-ag-purposes.json`, `gbn-ag-internal-market-purposes.json` and `gbn-ag-goods-certified-as.json` in trade-imports-schemas, each with its list's `urlId`. The frontend stores its own keys, so `Clause` translates them when the event is built and stored notifications keep the keys. `carrier.partyTypeCode` works the same way: `TradeParty` translates the stored transporter type to its `gbn-ag-transporter-types.json` code, `Commercial` to `COMMERCIAL_TRANSPORTER` and `Private` to `PRIVATE_TRANSPORTER`. A stored value its list has no code for is sent unchanged and logged at warn by `CodedJourneyAnswer`, so the value still reaches PIMS and the missing code shows in the logs; a value added to a frontend list needs its code added to the record that translates it, and, for the three clause lists, to the list in trade-imports-schemas as well. The transporter types are a mixed list — TRACES has a code for a commercial transporter but none for a private one — so `gbn-ag-transporter-types.json` holds both, the way the clause lists do. Animal identifiers carry the `animal_identifier_types` list's `urlId`.

The region of origin code reaches the event only when the region-of-origin answer requires it, as a stored code can remain after a 'no' answer.

The event carries no `exchangedDocument.issuer`: the contact address page is out of the journey.

A trade line's quantity (`specifiedLineTradeDelivery.productUnitQuantity.content`) is its species' number of animals (`TradeLineItem.fromSpecies`). A commodity with no species line publishes its total number of animals (`fromComplementTotals`). The number of animals is an `Integer` and is published as entered.

`applicableClassification` carries no `urlId`, and that is the contract rather than a gap: a commodity code comes from Defra MDM, which serves no dereferenceable list, so nothing names one. See "MDM-sourced value spaces" in `schemas/README.md` in trade-imports-schemas.

Open gaps, where the event leaves a field empty until the source data or a decision exists:

- Party `identifier` and `partyRoleCode` are not set.
- Address `countryName` is not set: the notification holds only the country code.
- The final destination has no name or address: nothing collected says which address belongs to the holding.

## Logging

- Every message is fixed text. The context goes in key-value pairs that `EcsEventEncoder` writes in the nested form CDP keeps: `event.reference` (the notification reference), `event.reason`, `user.id`, `tenant.id` (the organisation, from `TraderOrganisationHeaderFilter` through the MDC) and `tenant.message` (every other value, written `name value, name value` by `NamedValuesText`). The method, path and trace ID ride on the MDC as `http.request.method`, `url.path` and `trace.id`; the response status is an integer key-value pair, `http.response.status_code`, on the response line, because an MDC value is a string and CDP types the field as a number.
- The outbox aggregate ID is never logged. `OutboxAggregateIds.referenceNumberOf` is the inverse of `OutboxAggregateIds.aggregateIdOf` and gives the bare reference for the lines that hold only an aggregate ID.
- The field choice for every service is in the workspace's `docs/best-practices/logging.md`.
- Unit tests change a shared logback logger's level while they run: `CapturedLogs.loggedBy` sets it to the level a test reads from, and `GlobalExceptionHandlerTest` turns the handler's logger off so the lines it expects do not fill the test output. Both rely on JUnit running tests one at a time, its default. Running them in parallel would let one test's level change reach another's.
