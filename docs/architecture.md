# trade-imports-ins-backend: design notes

## Address lookup

`GET /address-lookup` searches the DEFRA address lookup by postcode or by free text (`find`). It exists only where `address-lookup.api-url` is set.

### Turning it on

- `address-lookup.api-url` turns it on. cdp-app-config sets `ADDRESS_LOOKUP_API_URL` in the environments that run the lookup, and relaxed binding maps it to `address-lookup.api-url`. `application.yml` gives it no default, because a blank default would count as set; the `local` profile, which the workspace stack and `compose.yml` run, points it at the stub simulator. Where it is unset there are no address lookup beans and no bound settings. Where it is set, a blank identifier fails startup, because `AddressLookupProperties` is validated. `DefaultProfileIT` registers it as `address-lookup.api-url`, because only the operating system environment gets relaxed binding.
- No Spring profile is derived from `ENVIRONMENT`. With one derived from it, an unset `ENVIRONMENT` would boot the `local` profile on real infrastructure, and an `application-<environment>.yml` added for any other reason would change that CDP environment. `AddressLookupOffByDefaultIT` checks the endpoint is absent with no setting.
- `AddressLookupConfig` builds the client. `FederatedTokenConfig`, `AddressLookupController` and `AddressLookupProperties` are found by scanning, so each repeats `@ConditionalOnProperty(prefix = "address-lookup", name = "api-url")`. Without it, scanning would register them everywhere, and the properties would fail validation where no values are set.
- `FederatedTokenConfig` builds the one OAuth2 `ClientRegistration` from `AddressLookupProperties`, so the registration and the lookup read the same environment variables. Boot's own registration properties are not used.
- The controller must be a scanned `@RestController`: Spring MVC registers only `@Controller` stereotypes as handlers.
- `AddressLookupClient` is a plain class made only by `AddressLookupConfig`, so scanning cannot register it twice.
- The pom uses the bare `spring-security-oauth2-client`, not a Boot security module. Spring Boot 4 adds default web security only through its own security modules, such as `spring-boot-security-oauth2-client`, so with the bare client no `SecurityFilterChain` or generated-password user exists and no endpoint asks for credentials. `FederatedTokenConfig` builds every OAuth2 client bean itself, so no Boot auto-configuration is needed.
- `NoWebSecurityIT` fails if a Boot security module reaches the classpath: it checks there is no `SecurityFilterChain` or `UserDetailsService` and that `/notifications` and `/health` answer without credentials. It turns the address lookup on, so the OAuth2 client beans exist while it runs.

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
- The address lookup's calls, its STS and Entra hops included, are not recorded as `external.call.*` or `external.dependency.available`, and need not be. The lookup backs a spike page and runs only where `ADDRESS_LOOKUP_API_URL` is set (CDP dev and the `local` profile), so nothing in test or production depends on it. It has its own `addressLookup.*` counters (see "Address lookup").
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

- CDP sends egress through its proxy, named by `HTTP_PROXY`. `ProxyConfig` parses it once, and each HTTP client builder that needs it sets it on itself: `FederatedTokenConfig` gives the STS client's `Apache5HttpClient` its `ProxyConfiguration`, and `RestClientConfig` gives the JDK `HttpClient` behind the address lookup's Entra and API calls its `ProxySelector`. Nothing sets the JVM proxy properties or the default `ProxySelector`, and the STS client ignores both and the proxy environment variables. The SQS client's `NettyNioAsyncHttpClient` keeps the SDK's defaults, which read `HTTP_PROXY` and `NO_PROXY`; CDP's `NO_PROXY` lists the SQS endpoint, so it connects direct. The proxy routes internal `*.cdp-int.defra.cloud` URLs itself, so no client needs a bypass list.
- An `HTTP_PROXY` that is set but is not `http://host:port` fails startup, with any credentials in the message replaced by `***` and the parse failure's stand-in, which names its class but never its message, as the cause. A service that went direct would time out on every call instead.
- `AwsThroughCdpProxyIT` covers the path no other test takes: HTTPS through a CONNECT proxy. It points the STS client at an `.invalid` host with the application's `HTTP_PROXY` setting naming Squid, and checks Squid's access log for the CONNECT to that host. The call fails, because the host does not exist, so the test needs no TLS endpoint and changes no JVM trust setting, and a client that skips the proxy fails it on any host.
- `NotificationQueueOverTlsIT` covers the SQS path CDP takes: the listener's `NettyNioAsyncHttpClient` reaching the queue directly over HTTPS. Floci serves TLS with a self-signed certificate, the test makes the JVM trust only that certificate's issuer, and a message sent to the queue must be received and stored. It runs in its own Spring context, apart from `IntegrationBase`, because it points the SQS endpoint at a different Floci.
- `RestClientConfigTest` checks the `RestClient` sends no `Accept-Encoding` header, so an upstream or the proxy is never asked to compress a reply.

## AWS SDK HTTP clients

- Each SDK client names its HTTP client on its builder: `Apache5HttpClient` for the sync STS client, `NettyNioAsyncHttpClient` for the async SQS client. The SDK never picks one by classpath discovery, so tests run the client production runs.
- The pom declares `apache5-client`, versioned by the SDK BOM, and nothing else from Apache HttpComponents: `httpclient5`, `httpcore5` and `httpcore5-h2` come in through it at the versions the Spring Boot parent manages. Do not pin one of them alone: `httpclient5` calls into `httpcore5` classes that change between minors, and a mismatched pair fails only on the TLS-through-proxy path CDP takes.
- Spring Boot 4.1 manages `httpclient5` 5.6.5 and `httpcore5` 5.4.4, no older than the pair the SDK is built against. The service runs on Boot's pair. If a Boot or SDK bump turns `AwsThroughCdpProxyIT` or `HttpClientPairTest` red, override Boot's `httpclient5.version` and `httpcore5.version` properties together, to the pair the SDK release names.
- `HttpClientPairTest` reads the `httpcore5` version the `httpclient5` on the classpath was built against, from its `META-INF/DEPENDENCIES`, and fails when the `httpcore5` or `httpcore5-h2` on the classpath is older. That catches a lone override of one of Boot's properties.
- The `dependency-convergence` Maven Enforcer execution fails `verify` when one HttpComponents, AWS SDK, Spring Cloud AWS or Jackson artifact resolves to two versions in the tree, such as a hand-pinned `httpclient5` beside the one `apache5-client` brings. It does not see a lone property override, because Boot's dependency management makes every path agree; `HttpClientPairTest` covers that.
- The pom imports the AWS SDK BOM before the Spring Cloud AWS BOM. Spring Cloud AWS manages an older SDK, and the first import to manage an artifact sets its version, so swapping them puts the older SDK on the classpath. Dependabot moves both in its `aws-sdk` group.

## Build

- Surefire and Failsafe both run tests with `@{argLine} -javaagent:${org.mockito:mockito-core:jar}`. The `@{argLine}` late-binds JaCoCo's `-javaagent`, which `prepare-agent` sets after the plugin configuration is read. The `dependency-paths` execution of `dependency:properties` sets the Mockito jar's path, so Mockito loads as an agent at start-up instead of attaching itself, which a future JDK will refuse. The JaCoCo report is written at `verify`, beside the coverage check.

### Toolchain

- The Maven wrapper (`mvnw`, `.mvn/wrapper/maven-wrapper.properties`) is the Maven every build runs: CI, the Dockerfile, `docker/dev-run.sh` and the commands in `README.md`. `distributionSha256Sum` is the SHA-256 of the Maven zip `distributionUrl` names, so the wrapper refuses a download that differs. Dependabot's `maven` ecosystem reads only `pom.xml`, so nothing moves the wrapper yet: a Maven upgrade changes `distributionUrl` and `distributionSha256Sum` together, by hand, with `./mvnw wrapper:wrapper -Dmaven=<version> -Dtype=only-script` and the new checksum. The `build-tools` Enforcer execution refuses a Maven older than 3.9.0 and a JDK older than `<java.version>`.
- The Java major is written in three places that cannot read each other: `.java-version`, which CI's `setup-java` and local version managers read; `<java.version>` in `pom.xml`, which Spring Boot turns into the compiler's `release`; and the `amazoncorretto` tag in the Dockerfile, because the CDP build action passes no build arguments. `JavaVersionPinsTest` fails when they name different majors.
- Every Dockerfile stage starts `FROM corretto`, a stage named once from a full `amazoncorretto` tag such as `25.0.5-alpine3.24`. Dependabot's `docker` ecosystem reads only a `FROM` line with a literal tag, so the tag cannot sit in an `ARG`.

### Dependencies

- No Spring Cloud release train is on the classpath, so none is managed here. Spring Cloud AWS is a separate release train, imported through `spring-cloud-aws-dependencies`.
- The service runs on Spring Boot 4.1 with Spring Cloud AWS 4.2. Boot manages Jackson 3 (`tools.jackson`), Tomcat 11, Netty 4.2 and Testcontainers 2, and the pom overrides none of them. Netty arrives at run time through the AWS SDK's `netty-nio-client`, which the async SQS client uses.
- Each version family the pom sets takes its version from one property: `amazon.awssdk.version` for the AWS SDK BOM, `spring-cloud-aws.version` and `lombok.version`.
- Jackson 2 (`com.fasterxml.jackson`) is still on the compile classpath, through `aws-embedded-metrics` and springdoc, so an old import compiles and silently bypasses Boot's mapper settings. The `noJackson2DataBinding` Checkstyle rule refuses imports from `com.fasterxml.jackson.databind` and `com.fasterxml.jackson.core`. `com.fasterxml.jackson.annotation` is the package Jackson 3 reads too, so it stays allowed. `CapturingEmfEnvironment` is exempt, because the metrics library's `serialize()` still throws Jackson 2's exception.
- `spring.jackson.use-jackson2-defaults` keeps Jackson 2's reading and writing defaults for Boot's mapper: text after the JSON in an SQS message is ignored, a missing primitive reads as its default, and properties keep their declared order. It turns off `detect-parameter-names`, which Spring Boot otherwise sets, so `application.yml` turns it back on. `NotificationSqsListenerIT` fails without it. The mapper `FederatedTokenConfig` builds for the token's claims does not get these settings.
- Mongo's connection settings live under `spring.mongodb`, where Spring Boot reads them, and `auto-index-creation` under `spring.data.mongodb`, where Spring Data reads it. `MongoConfig` reads the connection pool, read preference and write concern from `spring.mongodb` too. `management.health.mongodb.enabled: false` keeps Mongo out of `/health`, so the CDP health check passes while Mongo is unreachable.
- Publish submits the resolved Maven tree to GitHub's dependency graph, so Dependabot alerts cover transitive dependencies.

### Test container images

- Each image an integration test starts is named once, in `src/test/resources/containers/<name>.Dockerfile`, a single `FROM` line Dependabot's `docker` ecosystem moves. Tests read it with `ContainerImages.named("<name>")`, and the `containerImageFromDockerfile` Checkstyle rules refuse an image written in Java: a string passed to a container's constructor, `DockerImageName.parse` or `RemoteDockerImage`, and any string shaped like `owner/name:tag`, `owner/name@sha256:…` or `name:latest`, wherever it is. A bare official image such as `"mongo:7.0"` is not caught by shape, because `host:port` strings look the same. `ContainerImagesTest` fails on a missing tag, on `latest`, and on a tag that is only a major or a major and minor, such as `7.0`, because the image behind it changes with each patch release.
- Floci and Mongo run the versions the workspace stack pins, so the tests and the stack agree. The local `compose.yml` runs the same Floci and Mongo. Squid's container is ready once its port listens.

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
