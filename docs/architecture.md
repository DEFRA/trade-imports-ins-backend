# trade-imports-ins-backend: design notes

## Address lookup

`GET /address-lookup` searches the DEFRA address lookup by postcode or by free text (`find`). It exists only where `address-lookup.enabled` is `true`.

### Turning it on

- `address-lookup.enabled` comes from `ADDRESS_LOOKUP_ENABLED`, which cdp-app-config sets per environment. It defaults to `false` in `application.yml` and to `true` in the `local` profile, which the workspace stack and `compose.yml` run. Where it is off there are no address lookup beans and no bound settings. Where it is on, a blank URL or identifier fails startup, because `AddressLookupProperties` is validated.
- No Spring profile is derived from `ENVIRONMENT`. With one derived from it, an unset `ENVIRONMENT` would boot the `local` profile on real infrastructure, and an `application-<environment>.yml` added for any other reason would change that CDP environment. `AddressLookupOffByDefaultIT` checks the endpoint is absent with no setting.
- `AddressLookupConfig` builds the client. `FederatedTokenConfig`, `AddressLookupController` and `AddressLookupProperties` are found by scanning, so each repeats `@ConditionalOnProperty(prefix = "address-lookup", name = "enabled", havingValue = "true")`. Without it, scanning would register them everywhere, and the properties would fail validation where no values are set.
- `FederatedTokenConfig` builds the one OAuth2 `ClientRegistration` from `AddressLookupProperties`, so the registration and the lookup read the same environment variables. Boot's own registration properties are not used.
- The controller must be a scanned `@RestController`: Spring MVC registers only `@Controller` stereotypes as handlers.
- `AddressLookupClient` is a plain class made only by `AddressLookupConfig`, so scanning cannot register it twice.
- `NoWebSecurityIT` guards the `spring.autoconfigure.exclude` list in `application.yml`. The OAuth2 client puts `spring-security-config` on the classpath. Without every exclusion, Boot adds a `SecurityFilterChain` and a generated-password user, and existing endpoints demand credentials. The test turns the address lookup on because Boot adds its chain only once a client registration exists.
- The pom uses the bare `spring-security-oauth2-client`, not the starter, which would switch on Boot's default HTTP Basic.

### Token chain

- AWS STS `GetWebIdentityToken` mints a JWT. Entra `client_credentials` takes it as the `client_assertion` and returns an access token. No client secret is stored.
- Spring Security does not know STS. A parameters converter on the client-credentials token response client is the hook that adds the assertion. The authorized-client manager caches and renews the Entra token, so STS runs once per token, not once per search.
- One application-scoped principal is used for every call, so Spring Security caches one Entra token rather than one per user.
- The Entra `RestClient` reuses the shared builder for the proxy-aware request factory and trace propagation, but replaces its message converters. Without `OAuth2AccessTokenResponseHttpMessageConverter` the token response never becomes an `OAuth2AccessTokenResponse`, and Spring fails with "accessToken cannot be null".
- The lookup `RestClient` carries `OAuth2ClientHttpRequestInterceptor`, which attaches the bearer token. A second interceptor, registered after it, logs the authorization scheme and token length, never the token. A token that was obtained does not prove it reached the gateway.
- With an STS endpoint override, the client points at the stub's simulator, which does not check signatures. The SDK still signs, so placeholder credentials let a native run work with no AWS set-up. Without an override, the default credentials provider is set explicitly: in CDP the container credentials make the assertion's subject the service's own role ARN.

### Logging

- At start-up the client logs its identifiers (API URL, tenant, client id, scope). In dev the likeliest failure is configuration, and a wrong value shows up as a refusal that looks like something else. No token, assertion or secret is logged.
- An API Management `validate-jwt` policy matches `aud` and `iss` exactly and refuses with only "missing or invalid", so the access token's claims are logged. The token is not.
- The STS assertion is not logged. Its expiry is, to show the hop ran and honoured the requested duration.
- The Entra call logs once each time it runs. It runs only when the cached token has expired, so its absence from the logs shows that a search reused a token.
- A refusal logs the status, in `http.response.status_code`, and the `WWW-Authenticate` header, in `tenant.message`. It logs no body and no search term or postcode, because the gateway's body can echo them back and an address is personal data. The status alone cannot tell a rejected token from a missing subscription key; the header usually can.
- An STS failure answers `STS_FAILED` rather than a 500. A native run with no AWS credentials is the usual cause.

### Retry on 401

- Spring renews the token when it expires, but a token can stop being accepted before then, for example after a registration is revoked. The cached token would then be refused until it expires, for up to an hour.
- On a 401 the client evicts the cached token and retries once. A second 401 means the token is not the problem: a wrong audience answers the same way. The lookup is shared across the estate at 300 requests a minute, so the client does not retry again.

### Asking for both postcode and find

A call can be one search or the other. A request with both answers 400 rather than quietly running the postcode search. The controller handles its own `ResponseStatusException`; otherwise `GlobalExceptionHandler`'s `RuntimeException` handler would turn the 400 into a 500.

### Timings and metrics

- The lookup time is measured around the whole exchange. On a cold search that includes the STS and Entra hops, which Spring Security runs inside it. `LookupTimings` takes them back off, so `lookupMs` is the gateway's own time on a cold or a warm search.
- `stsMs` and `entraMs` are null on a warm search, so a cold search and a cached one have different shapes.
- Every address lookup metric is a counter with its dimension in its name, such as `addressLookup.outcome.results`. They reach CloudWatch as every other meter does (see "Metrics and dependency call logging").
- Durations are counters too, so there are no percentiles. Mean lookup time is `addressLookup.durationMs.lookup` divided by `addressLookup.searches`.
- Every counter is registered at zero up front. `EmfMeterRegistry` publishes every registered counter each step, zero included, so CloudWatch has a datapoint for every mode, outcome and failure reason from start-up, even one no search has reached yet.

## Metrics and dependency call logging

- Every metric is a Micrometer meter. `EmfMeterRegistry` publishes them to CloudWatch as Embedded Metric Format once a step (`aws.emf.step`, one minute), in the `trade-imports-ins-backend` namespace, with a meter's tags as its only dimensions. A counter publishes its count for the step. A timer publishes every value recorded in the step, so CloudWatch works out the count, average, p95 and maximum.
- `management.metrics.enable` in `application.yml` is the allowlist. A meter whose name is not on it is a no-op, with no error.
- Every call to MongoDB and SQS is recorded as `external.call.duration` and `external.call.failure`, tagged `dependency` and `operation`. MongoDB commands are measured by the driver's command listener (`MongoCallRecorder`) and SQS calls by an AWS SDK interceptor on the client (`AwsCallRecorder`), so a call made anywhere is caught. An SQS call is one SDK execution, its retries counted in its duration, and its `operation` is the SDK action in kebab case (`ReceiveMessage` as `receive-message`), or `other` for an action outside the known set. A MongoDB duplicate key is a success: the server did what was asked.
- The address lookup's calls, its STS and Entra hops included, are not recorded as `external.call.*` or `external.dependency.available`, and need not be. The lookup backs a spike page and runs only where `ADDRESS_LOOKUP_ENABLED` is `true` (CDP dev and the `local` profile), so nothing in test or production depends on it. It has its own `addressLookup.*` counters (see "Address lookup").
- Each recorded call also writes one log line, `External call succeeded` or `External call failed` (a failure with no recorded start reads `External call failure with no start time recorded`), with nested ECS `event.*` fields (`event.category`, `event.action` and `event.outcome`, plus `event.duration` on a timed call's line only), a failure's `error.type` and `error.message`, and the `trace.id` of the request or queue message being handled. A queue message's `trace.id` is its `correlationId` message attribute, which the animals backend sets to the `trace.id` of the request that raised the event, so one search finds both services' lines. A message with no `correlationId` uses its SQS message id. CDP keeps `event.*` only when it is nested, which is why `EcsEventEncoder` replaces the stock ECS encoder.
- `external.dependency.available` is 1 or 0 per dependency. While a dependency's state is unknown the gauge reads NaN and publishes nothing, so an alert on it has to handle missing data. For MongoDB it follows the driver's own server checks (`MongoAvailability`), and is unknown until a server accepts writes or every server has been checked. For SQS it is the outcome of the last call, unknown until the first one, which stays fresh because the listener polls every few seconds. Neither is part of `/health`, which CDP uses to decide whether a task is alive.
- `notification.ins.sqs.messages`, tagged `outcome`, counts each receive the listener handles, not each message: `processed`, `skipped` (deleted unstored because the stored notification already holds that version or a later one, as after a redelivery or an out-of-order event; logged once at INFO as `Skipped stale event` with the notification reference in `event.reference` and the incoming version and the stored one in `tenant.message`), `retried` (left on the queue for another attempt) and `discarded` (deleted unprocessed). A message that fails three times and then succeeds counts as 3 `retried` and 1 `processed`. The service cannot see a message move to the dead-letter queue. SQS moves it there after the queue's maximum receive count, so every receive of a dead-lettered message, the last one included, counts as `retried`, and dead-lettering shows only in the queue's own AWS metrics.
- `@Timed` records `controller.*`, `service.*` and `listener.notification.time` per call. It works only through the Spring proxy: on a public method called from another bean.

## Logging

- Every message is fixed text. The context goes in key-value pairs that `EcsEventEncoder` writes in the nested form CDP keeps: `event.reference` (the notification reference, taken from a queue message's aggregate ID by `NotificationReference`), `event.reason`, `tenant.id` (the organisation, which `TraderOrganisationHeaderFilter` puts in the MDC for the lines logged while a `/notifications` request is handled) and `tenant.message` (every other value, written `name value, name value` by `NamedValuesText`). The method, path and trace ID ride on the MDC as `http.request.method`, `url.path` and `trace.id`. `RequestTracingFilter` sets all three for an HTTP request and writes `Response sent` at DEBUG, with `http.response.status_code`. `TraceContext` sets `trace.id` for a queue message.
- A call recorded by `ExternalCallRecorder` writes a failure's `error.type` and `error.message` as key-value pairs. An unexpected error, and any other call that fails with an exception, is logged with its throwable, and the encoder writes the flat `error.type`, `error.message` and `error.stack_trace` from it. An address lookup refusal is a response rather than an exception, so its line has no throwable (see "Address lookup").
- The build writes every line the tests log to `target/ecs-logs/`, and `.github/scripts` runs them through `@defra/cdp-log-pipeline` in the `Log check` job, after the `build` job's Maven run, so a field CDP would drop fails that job.
- The field choice for every service is in the workspace's `docs/best-practices/logging.md`.

## Notification dates

- `arrivalDate` is a calendar date: a `LocalDate` on the document and in the API, `YYYY-MM-DD` on the wire, and a string in Mongo. The pair of converters in `LocalDateStringConverters`, registered in `MongoConfig`, stores it as that string. Without them Spring Data writes a BSON date at midnight in the JVM's zone, and the stored day then depends on where the service runs. `YYYY-MM-DD` strings sort in date order, so the `arrivalDate` sort and the `organisation_status_sort_fields` index work on the string.
- The GBN-AG event carries the arrival as an instant, `scheduledOccurrenceDateTime`, because PIMS needs one. The animals backend writes it at the start of the chosen day in UTC, so `NotificationUpsertService` takes the day back in UTC, whatever the JVM's zone.
- `lastUpdated` is a moment: an `Instant`, RFC 3339 with a `Z` on the wire, and a BSON date in Mongo.

## Notification upserts

- `NotificationUpsertService` writes each event in one Mongo upsert whose query matches only a stored `aggregateVersion` lower than the incoming one. Concurrent events for the same notification and out-of-order redelivery both converge on the highest version, with no read-then-write race.
- `originCountrySubdivisionCode` is the origin's sub-division with UNCL3227 location function 106, which the code list calls "Region of origin". INS uses it for the country subdivision the goods came from, and does not store a region of origin code. A country can carry other sub-divisions too, so the code is picked by its function, not its position.
- The subdivision belongs to the origin it arrived with. An event that carries an origin with no subdivision, such as an amendment from the Canary Islands to mainland France, clears it. An event with no origin at all, such as a lifecycle event, leaves it alone.

## Outbound proxy

- CDP sends egress through its proxy, named by `HTTP_PROXY`. `ProxyConfig` parses it once, and each HTTP client builder that needs it sets it on itself: `FederatedTokenConfig` gives the STS client's `Apache5HttpClient` its `ProxyConfiguration`, and `RestClientConfig` gives the JDK `HttpClient` behind the address lookup's Entra and API calls its `ProxySelector`. Nothing sets the JVM proxy properties or the default `ProxySelector`, and the STS client ignores both and the proxy environment variables, so a client built without the proxy goes direct. The SQS client's `NettyNioAsyncHttpClient` gets `ProxyConfig.directNettyProxyConfiguration()`, which turns off the SDK's default reading of the JVM proxy properties and the `HTTP_PROXY` and `NO_PROXY` environment variables, so it connects direct whatever they say. CDP allows that because its `NO_PROXY` lists the SQS endpoint. The proxy routes internal `*.cdp-int.defra.cloud` URLs itself, so no client needs a bypass list.
- An `HTTP_PROXY` that is set but is not `http://host:port` fails startup, with any credentials in the message replaced by `***` and the parse failure's stand-in, which names its class but never its message, as the cause. A service that went direct would time out on every call instead.
- `AwsThroughCdpProxyIT` covers the path no other test takes: HTTPS through a CONNECT proxy. It checks Squid's access log for the CONNECT tunnel to Floci, so a client that skips the proxy fails it even on a host where a direct connection would succeed. It also checks the SQS client reaches its queue with Squid seeing nothing while the application's `HTTP_PROXY` setting points at Squid, so a proxy given to it by mistake fails the test. It sets no proxy environment variable or JVM property, so `ProxyConfigTest` checks the SQS client's proxy settings ignore them. Squid's `read_timeout` is 2 seconds there, so the idle pooled tunnel closes and is logged while the test waits.
- `AwsThroughCdpProxyIT` trusts Floci's CA by setting the JVM trust-store properties while its class runs, and clears them after it, because the application's STS client takes its trust from those properties. The JVM's default `SSLContext` is built once, from whatever trust store is set when something first asks for it. If that happens while Floci's store is set, every later test class in the same Failsafe fork that relies on the default `SSLContext` trusts only Floci. A test that needs public CAs and fails only after this class has run is that, not a flaky test.

## AWS SDK HTTP clients

- Each SDK client names its HTTP client on its builder: `Apache5HttpClient` for the sync STS client, `NettyNioAsyncHttpClient` for the async SQS client. The SDK never picks one by classpath discovery, so tests run the client production runs.
- The pom declares `apache5-client`, versioned by the SDK BOM, and nothing else from Apache HttpComponents: `httpclient5`, `httpcore5` and `httpcore5-h2` come in through it at the versions the Spring Boot parent manages. Do not pin one of them alone: `httpclient5` calls into `httpcore5` classes that change between minors, and a mismatched pair fails only on the TLS-through-proxy path CDP takes.
- The SDK is built against `httpclient5` 5.6.4 and `httpcore5` 5.4.3, and Spring Boot 3.5 manages them down to 5.5.2 and 5.3.6. The service runs on Boot's pair because `AwsThroughCdpProxyIT` proves the SDK works on it on the path CDP takes. If a Boot or SDK bump turns that test red, override Boot's `httpclient5.version` and `httpcore5.version` properties together, to the pair the SDK release names.
- `HttpClientPairTest` reads the `httpcore5` version the `httpclient5` on the classpath was built against, from its `META-INF/DEPENDENCIES`, and fails when the `httpcore5` or `httpcore5-h2` on the classpath is older. That catches a lone override of one of Boot's properties.
- The `dependency-convergence` Maven Enforcer execution fails `verify` when one HttpComponents, AWS SDK, Spring Cloud AWS, Jackson or BouncyCastle artifact resolves to two versions in the tree, such as a hand-pinned `httpclient5` beside the one `apache5-client` brings. It does not see a lone property override, because Boot's dependency management makes every path agree; `HttpClientPairTest` covers that. The same execution bans `bcprov-jdk18on` below 1.87 and the old `bcprov-jdk15on`, so a library that brings BouncyCastle later cannot bring a release with a known advisory.
- The pom imports the AWS SDK BOM before the Spring Cloud AWS BOM. Spring Cloud AWS manages an older SDK, and the first import to manage an artifact sets its version, so swapping them puts the older SDK on the classpath. Dependabot moves both in its `aws-sdk` group.

## Build

- Surefire and Failsafe both run tests with `@{argLine} -javaagent:${org.mockito:mockito-core:jar}`. The `@{argLine}` late-binds JaCoCo's `-javaagent`, which `prepare-agent` sets after the plugin configuration is read. The `dependency-paths` execution of `dependency:properties` sets the Mockito jar's path, so Mockito loads as an agent at start-up instead of attaching itself, which a future JDK will refuse. The JaCoCo report is written at `verify`, beside the coverage check.

### Toolchain

- The Maven wrapper (`mvnw`, `.mvn/wrapper/maven-wrapper.properties`) is the Maven every build runs: CI, the Dockerfile, `docker/dev-run.sh` and the commands in `README.md`. `distributionSha256Sum` is the SHA-256 of the Maven zip `distributionUrl` names, so the wrapper refuses a download that differs. Dependabot's `maven` ecosystem reads only `pom.xml`, so nothing moves the wrapper yet: a Maven upgrade changes `distributionUrl` and `distributionSha256Sum` together, by hand, with `./mvnw wrapper:wrapper -Dmaven=<version> -Dtype=only-script` and the new checksum. The `build-tools` Enforcer execution refuses a Maven older than 3.9.0 and a JDK older than `<java.version>`.
- The Java major is written in three places that cannot read each other: `.java-version`, which CI's `setup-java` and local version managers read; `<java.version>` in `pom.xml`, which Spring Boot turns into the compiler's `release`; and the `amazoncorretto` tag in the Dockerfile, because the CDP build action passes no build arguments. `JavaVersionPinsTest` fails when they name different majors.
- Every Dockerfile stage starts `FROM corretto`, a stage named once from a full `amazoncorretto` tag such as `25.0.5-alpine3.24`. Dependabot's `docker` ecosystem reads only a `FROM` line with a literal tag, so the tag cannot sit in an `ARG`.

### Dependencies

- `dependency:analyze-only` (execution `declared-dependencies`) runs before the tests and fails the build on a declared dependency nothing uses, or a used one the pom does not declare. A starter is an empty jar that only brings other libraries in, so the check always reports it unused: each starter the service runs on is listed by name in the ignore list, with springdoc's starter, the Spring Cloud AWS SQS starter, `spring-security-config` and the Prometheus registry, which bring code in at run time. A starter added to the pom fails the build until it is listed too. The libraries those starters and the declared AWS and OAuth2 clients bring are ignored when used undeclared. A new library goes in the pom, and only goes in an ignore list when the same holds for it. It skips when `maven.test.skip` is set, because test-scope dependencies would then look unused.
- No BouncyCastle and no Spring Cloud release train is on the classpath, so neither is managed here. Spring Cloud AWS is a separate release train, imported through `spring-cloud-aws-dependencies`.
- `maven-dependency-plugin.version` overrides the 3.8.1 Spring Boot 3.5 manages, because 3.8.1 cannot read Java 25 class files. The plugin element names the property in its `<version>`, so Dependabot sees it and moves it.
- Each version family takes its version from one property: `amazon.awssdk.version` for the AWS SDK BOM, `spring-cloud-aws.version`, `testcontainers.version`, `lombok.version`, `tomcat.version` and `netty.version`.
- `tomcat.version` and `netty.version` are Spring Boot's own properties, set here to a newer patch on the line Boot 3.5 runs (Tomcat 10.1, Netty 4.1), because Boot's releases lag the fixes for advisories against them. Dependabot moves a property only when a dependency in this pom names it, so `dependencyManagement` declares `tomcat-embed-core` with `tomcat.version` and imports `netty-bom` with `netty.version`; Boot's own management of the other Tomcat and Netty artifacts reads the same properties. The workspace's `tomcat` and `netty` dependency sets keep each override on its line, since Tomcat 11 and Netty 4.2 need Spring Boot 4. Netty arrives at run time through the AWS SDK's `netty-nio-client`, which the async SQS client uses. Moving to Spring Boot 4 removes both overrides.
- Publish submits the resolved Maven tree to GitHub's dependency graph, so Dependabot alerts cover transitive dependencies.

### Test container images

- Each image an integration test starts is named once, in `src/test/resources/containers/<name>.Dockerfile`, a single `FROM` line Dependabot's `docker` ecosystem moves. Tests read it with `ContainerImages.named("<name>")`, and the `containerImageFromDockerfile` Checkstyle rules refuse an image written in Java: a string passed to a container's constructor, `DockerImageName.parse` or `RemoteDockerImage`, and any string shaped like `owner/name:tag`, `owner/name@sha256:…` or `name:latest`, wherever it is. A bare official image such as `"mongo:7.0"` is not caught by shape, because `host:port` strings look the same. `ContainerImagesTest` fails on a missing tag, on `latest`, and on a tag that is only a major or a major and minor, such as `7.0`, because the image behind it changes with each patch release.
- Floci and Mongo run the versions the workspace stack pins, so the tests and the stack agree. The local `compose.yml` runs the same Mongo. Squid runs the release `latest` pointed at when it was pinned, `6.6-24.04_beta`, where `_beta` is Ubuntu's release channel, not a Squid beta. The `7.2-26.04` image does not log the line the tests wait for, so moving to it is a change to the test, not a tag bump.

## Error responses

`GlobalExceptionHandler` handles only application exceptions. Spring's own exceptions, such as a 404 for an unknown path, keep Spring's responses.

## TLS

`TrustStoreConfiguration` builds an `SSLContext` that tries the JVM's default trust store first and then the CDP root CA from `cdp.certificate`. It runs at highest precedence so the context exists before the Mongo client and HTTP clients are made.

## Default profile test

- `DefaultProfileIT` boots the service with no Spring profile, configured only through the variable names CDP sets (`MONGO_URI`, `TRUSTSTORE_CDP_ROOT_CA`, `ENVIRONMENT`, and those in the service's cdp-app-config file), so `application.yml` is what it reads, as on CDP. Every other integration test runs on the `integration-test` profile, which turns Mongo TLS off.
- Its Mongo requires TLS, with a certificate for `localhost` that `LocalhostTlsCertificate` makes with the JDK's `keytool` at test time, so no private key is kept in the repo. The certificate reaches the service as `TRUSTSTORE_CDP_ROOT_CA`, Base64-encoded PEM, as CDP passes its root certificate, so a Mongo client that stopped trusting `TrustStoreConfiguration`'s context fails the test. TLS is switched on by `tls=true` in `MONGO_URI`, as in CDP's URI.
- `NOTIFICATION_SQS_QUEUE_URL` names a queue in an account that does not exist, and the test has no AWS credentials. The listener still starts, and each poll fails and logs an error, as on CDP when the task role cannot read the queue; the context stays up.
- It sets `logging.config` to `logback-integration-test.xml`, as the `integration-test` profile does. Spring Boot configures Logback once for the whole test JVM, from whichever context starts first and until that context closes, so a context on another logging configuration changes the console format the other integration tests read.
- It sets `AWS_EMF_ENVIRONMENT` to `Local`, the EMF environment `EmfMeterRegistryIT` writes to. The EMF library resolves its environment once per JVM and keeps it, so a context that left it to be detected would send every later test's metrics to an agent that is not there.

## Aggregated notification upsert

`NotificationUpsertService` applies each animals outbox event to the INS read model in one MongoDB upsert. The query matches `_id` and `aggregateVersion` less than the incoming version, so concurrent or out-of-order events converge on the highest applied version without a separate read.

Origin country subdivision is taken from the GBN-AG sub-division whose function type code is `106` (UNCL3227 region of origin), not from position in the array and not from `regionOfOriginCode`, which INS does not store. When an event carries an origin country without a subdivision, any stored subdivision is cleared; when an event carries no origin (for example a lifecycle message with no `data` payload), subdivision is left unchanged.

The dashboard `commodity` field is the first trade line's `description`, or `commonName` when description is absent. When the commonName fallback is used, a log line records the notification reference in `event.reference` and the incoming version in `tenant.message`.
