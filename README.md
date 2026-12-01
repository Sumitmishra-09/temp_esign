# HDB eSign mock — token, create, document details and callback

This is a standalone Spring Boot project. Its contract sources are **ACT21 E-sign API_Leegality_Latest_231126.pdf** (token and create), **Webhook Response.odt** (callback), and section 3.3 of **HDBFS_HDB_EStampLeegality API_UD_V1.7 (1) (2).odt** (Get Document Detail). The earlier application is not a dependency.

There are **three inbound provider APIs and one independent outbound callback**. The mock sends the new ODT payload to your application's top-level `webhookurl`. Get Document Detail is a normal synchronous request/response API; calling it does not trigger signing or callback delivery.

| Operation | Direction | Method and path |
| --- | --- | --- |
| Get token | Your application → mock | `POST /gateway/security/getJsonWebToken` |
| Create eSign request | Your application → mock | `POST /Estamp_Leegality/1.0/eStampLeegality` |
| Get Document Detail | Your application → mock | `POST /Leegality_GetDocumentDetail/1.0/getDocumentDetail` |
| Signing callback | Mock → your application | `POST` to the complete `webhookurl` in your create request |

## Run

Requires Java 17+ and Maven 3.6.3+ to build. Run these commands **inside this folder**:

```sh
mvn clean package
java -jar target/hdb-esign-mock-v2-1.0.0.jar
```

An executable JAR is also provided in `target/`. Default address: `http://localhost:9091`. The Spring app now includes a callback receiver at **`http://localhost:9091/mock/callback`**, which is used by the examples. One Spring process handles the full local test; no separate Python receiver is needed. To test your application's handler later, put its complete URL in `webhookurl`. The mock must be able to reach that address; `localhost` refers to the machine/container running the mock.

Swagger UI: **http://localhost:9091/swagger-ui/index.html** (also `/swagger-ui.html`). OpenAPI JSON: **http://localhost:9091/v3/api-docs**. Swagger UI assets are packaged in the app and load without a CDN. Use **Authorize** to set Basic/gateway credentials, get a token, then set BearerAuth to that `accessToken`. Copy the returned `documentId` into Get Document Detail.

The OpenAPI document describes both request forms, the complete success response structures, outgoing callback, authentication and mock errors. It reflects whether details/callbacks are enabled and whether details requires Bearer auth. Its source is `src/main/resources/openapi.json`; regenerate it with `python3 scripts/generate_openapi.py` after changing the contract examples/schemas. This is a contract-first document, not an official provider specification.

**Signing is manual by default.** Creating a request and opening its signing page do not trigger the callback. Open each invitee's `signUrl` and click **Complete mock signing**. After all invitees complete, the mock posts the callback asynchronously. Repeated clicks do not enqueue another callback. The page also displays callback delivery status and has a PDF download link.

To opt into automatic signing after 10 seconds, including when nobody opens the page:

```sh
MOCK_AUTO_COMPLETE=true java -jar target/hdb-esign-mock-v2-1.0.0.jar
```

The previous default was automatic signing. This explains callback attempts before you opened a signing page: signing had already been simulated after the timer elapsed. `Callback failed ... ConnectException` means the callback destination could not be reached; it does not mean the create request failed. With the new default, no callback connection is attempted until all invitees click to complete signing. Remove any existing `MOCK_AUTO_COMPLETE=true` environment setting to use this default.

## Built-in Spring callback receiver

Use this top-level field in the create request:

```json
"webhookurl": "http://localhost:9091/mock/callback"
```

| Endpoint | Purpose |
| --- | --- |
| `POST /mock/callback` | Receives the documented callback JSON, stores it in memory and acknowledges with HTTP 204 |
| `GET /mock/callbacks` | Lists received document IDs, application IDs, IRNs, delivery counts and first/last received times |
| `GET /mock/callbacks/{documentId}` | Returns the latest received JSON payload, including Base64 PDF/audit; 404 before a callback is received |

The sender still makes an HTTP POST to the supplied `webhookurl`, even when it points back to this Spring app. Once the built-in receiver returns 204, `/mock/esign-requests` shows `CALLBACK_ACKNOWLEDGED`. The inbox only records deliveries to the built-in receiver; callbacks sent directly to your application are tracked by the request monitor instead. Repeated deliveries increment a count and replace that document's latest payload. Receiving a callback does not itself sign a document or change the sender's delivery status.

These mock helper routes require no authentication and are documented under **Mock callback receiver** in Swagger. There is no database: receipts and requests clear on restart. After restarting the new JAR, obtain a fresh token and create a new request. If you already imported the Postman collection, update its `callbackUrl` variable to `http://localhost:9091/mock/callback`; existing imports may still contain the old `http://localhost:9092/callback` value. Change the hostname/port in that URL when running Spring elsewhere.

## Get Document Detail and polling-only mode

Use the `documentId` returned by create as **`documentid`** in `examples/get-document-detail-request.json`, then:

```sh
curl -sS http://localhost:9091/Leegality_GetDocumentDetail/1.0/getDocumentDetail \
  -H 'Content-Type: application/json' \
  -H 'x-Gateway-APIKey: mock-key' \
  --data-binary @examples/get-document-detail-request.json
```

The preferred request matches the ODT's concrete example:

```json
{
  "leegalityGetDocumentDetailAPIRequest": {
    "messageHeader": {
      "source": "ServiceBus",
      "transactionId": "5454543",
      "dateTimeStamp": "11:12:13:00:00:00"
    },
    "messageBody": {"documentid": "DOCUMENT_ID_FROM_CREATE"}
  }
}
```

The ODT's field table instead lists flat `source_system`, `username`, `password`, `documentid`. That form is also accepted; see `examples/get-document-detail-flat-request.json`. Do not mix both forms. Both return the wrapped `leegalityGetDocumentDetailAPIResponse` example. Wrapped requests have their three header values echoed; flat requests receive a generated mock header. This flat-response behavior is a compatibility assumption because the document is inconsistent.

Details works before signing, after partial signing, after completion, and after callback delivery failure. Only a completed-success provider example was supplied; the mock's pending/partial/expired behavior is documented in [CONTRACT.md](docs/CONTRACT.md).

To test without webhooks:

```sh
MOCK_CALLBACK_ENABLED=false java -jar target/hdb-esign-mock-v2-1.0.0.jar
```

Complete signing on the dummy page, or additionally set `MOCK_AUTO_COMPLETE=true` to complete after the configured delay. Fetch the result through Get Document Detail. In this mode `webhookurl` may be absent, blank or null. Any supplied non-empty URL must still be HTTP(S). Set `MOCK_DOCUMENT_DETAILS_ENABLED=false` to disable the lookup route independently.

Only `Content-Type` and `x-Gateway-APIKey` are listed for details in the endpoint section. The original document also has a general missing-token error table. If your gateway requires token validation on this endpoint, start with `MOCK_DOCUMENT_DETAILS_REQUIRE_BEARER=true` and send the issued Bearer token. It is checked against the document's create source, not the request header's `ServiceBus` value.

## Monitor all eSign requests

```sh
# All requests, newest first:
curl -sS http://localhost:9091/mock/esign-requests
# Only requests waiting for signing:
curl -sS 'http://localhost:9091/mock/esign-requests?status=PENDING_ESIGN'
# Only callbacks acknowledged by the configured receiver:
curl -sS 'http://localhost:9091/mock/esign-requests?status=CALLBACK_ACKNOWLEDGED'
```

This read-only mock endpoint is available in Swagger under **Mock monitoring**. It requires no authentication and never signs requests or sends/retries callbacks. The response contains `total` (all requests in memory), `count` (matching rows) and `requests`. An empty application returns `{"total":0,"count":0,"requests":[]}`.

Each row contains `documentId`, `applicationId`, `irn`, `fileName`, overall `status`, `signingStatus`, creation/expiry/completion timestamps, invitee/signed counts, and a `callback` object. Callback metadata includes its own `status`, `attempts`, `lastHttpStatus`, `lastAttemptAt`, `acknowledgedAt`, `nextAttemptAt`, `lastError` and a readable `message`. Timestamps are UTC ISO-8601 strings; unavailable values are null. Credentials, PDF bytes and full callback payloads are omitted.

| Overall `status` / filter value | Meaning |
| --- | --- |
| `PENDING_ESIGN` | No invitee has signed yet |
| `PARTIALLY_SIGNED` | Some invitees have signed, others remain |
| `EXPIRED` | Signing is incomplete and the signing deadline has passed |
| `ESIGNED` | Signing completed with callbacks disabled |
| `CALLBACK_PENDING` | Signing completed; callback is queued |
| `CALLBACK_IN_PROGRESS` | Callback request is being sent; no acknowledgement yet |
| `CALLBACK_RETRYING` | A delivery failed and another attempt is scheduled |
| `CALLBACK_ACKNOWLEDGED` | The configured callback receiver returned HTTP 2xx |
| `CALLBACK_FAILED` | All configured delivery attempts failed |
| `CALLBACK_INTERRUPTED` | An attempt was interrupted, for example during shutdown |

`CALLBACK_ACKNOWLEDGED` means your HTTP receiver acknowledged the callback. It cannot prove that downstream business processing finished. Signing status remains `ESIGNED` if callback delivery fails. With callbacks disabled, `callback.status` is `DISABLED` and attempts stay at zero. The optional filter is case-sensitive; invalid/blank values return mock HTTP 400. All request history still resets on application restart.

## Try the full flow

With the Spring app already running, this optional HTTP client script calls the three provider APIs, completes signing and verifies the callback through the built-in Spring receiver. It does not start a Python server:

```sh
python3 scripts/smoke.py
# With MOCK_AUTO_COMPLETE=true, wait without clicking the signing page:
python3 scripts/smoke.py --wait-for-auto
# With MOCK_CALLBACK_ENABLED=false, complete on the page and poll the result:
python3 scripts/smoke.py --polling-only
```

Get a token:

```sh
curl -sS -u mock-user:mock-password \
  -H 'Content-Type: application/json' \
  --data-binary @examples/token-request.json \
  http://localhost:9091/gateway/security/getJsonWebToken
```

Use its `accessToken` below:

```sh
curl -sS http://localhost:9091/Estamp_Leegality/1.0/eStampLeegality \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer REPLACE_WITH_ACCESS_TOKEN' \
  -H 'x-Gateway-APIKey: mock-key' \
  -H 'client_id: mock-client' \
  -H 'client_secret: mock-secret' \
  -H 'sourceCode: Payout' \
  --data-binary @examples/create-request.json
```

`examples/create-request.json` includes **all request fields** from the PDF, with synthetic credentials, signer details and PDF content. The Postman collection saves `accessToken` from token and `documentId` from create, supplies both details-request forms and includes request monitoring and callback inbox lookups. Its `callbackUrl` defaults to the Spring receiver. Open the returned `signUrl` and click **Complete mock signing**, then inspect `/mock/callbacks`.

## Replacing the HDB host

The three documented **UAT paths and POST methods are preserved**. An application using these success contracts can point its provider base URL to this mock without remapping paths or success JSON fields. Read [the compatibility audit](docs/COMPATIBILITY.md) before treating that as a production guarantee: the supplied documents conflict and your application's client code and live HDB responses have not been tested here.

Default mock URLs are `http://localhost:9091/...`; the documented HDB UAT URLs use `https://<host>:5443/...`. To change **only the hostname** and retain HTTPS/5443, supply a PKCS12 keystore containing a certificate for the mock hostname that your application trusts:

```sh
export MOCK_TLS_KEYSTORE=file:/absolute/path/mock-server.p12
export MOCK_TLS_KEYSTORE_PASSWORD='your-keystore-password'
export MOCK_PUBLIC_BASE_URL=https://your-mock-host:5443
java -jar target/hdb-esign-mock-v2-1.0.0.jar --spring.profiles.active=hdb-https
```

Set `BIND_ADDRESS=0.0.0.0` if the application connects from another machine/container. No certificate or private key is bundled. The HTTPS profile configures the server; the calling application must trust its certificate. Set `MOCK_PUBLIC_BASE_URL` to the address browsers can reach so returned signing/download links use the right host. Application callback URLs still point to your application.

## Exact structure and discrepancies

Field names, nesting, JSON types and fixed success values follow the supplied examples. IDs, timestamps, signer details, URLs and PDF bytes are generated or taken from your request. JSON key order is not significant.

| Source difference or omission | Behavior in this mock |
| --- | --- |
| Standalone “Webhook Response” is identical to the original ODT's embedded Get Document Detail response | Same envelope used for both. Callback delivery remains as confirmed; Get Document Detail is a separate synchronous lookup. This does not establish the real provider's callback contract. |
| Details input table is flat but its request example is wrapped; output table names fields absent/differently cased in the example | Both inputs accepted; output follows the concrete embedded JSON example, not the conflicting output table. |
| Create has string `"success": "true"` and `"responseStatus": "Ok"`; callback has boolean `"success": true` and `"responseStatus": "ok"` | Preserved, including casing. |
| Callback contains outer `documentid`, inner `documentId`, `data.data`, array `requests`, string `irn`, null `folderId`, integer `status` | Preserved. A non-empty folder ID is echoed as a string; empty/null folder IDs become null. |
| ODT contains 13 identical `signers` entries for one request | No cardinality rule is supplied. The mock returns one signer per invitee, with synthetic pincode/state/title. The source fixture retains all 13 entries for reference. |
| ODT header timestamp is `11:12:13:00:00:00`, with no format definition | Uses current India time as `HH:mm:ss:00:00:00`. This is an explicit assumption; obtain the real format before relying on parsing it. |
| Different expiry formats | Create uses UTC ISO-8601; callback uses `dd-MM-yyyy HH:mm:ss` in Asia/Kolkata. Expiry is end-of-day after `expiryDays`, inferred from the create example. |
| PDF invitee webhook URLs start with invalid `httpscc://` | These invitee URLs are accepted as request fields but are not destinations. Delivery uses the top-level `webhookurl`, which must be HTTP(S). Synthetic examples use valid local URLs. |
| Callback headers/authentication, acknowledgement body, retry policy and event timing are absent | JSON POST, optional configured Authorization header, any HTTP 2xx acknowledges delivery, three attempts by default, unchanged payload on retry. No redirect following. These are mock choices. |
| Concrete token/create/details error responses and unsuccessful-signing callback examples are absent | The original ODT has a generic `sampleAPIResponse` error template and status codes, but no complete endpoint-specific mapping. Input/auth/not-found failures use mock-specific HTTP 400/401/404 with `{"mockError":"..."}`. No invented provider failure/rejection callback is emitted. |
| `fixedName`, `noName`, `supportingDocuments` are empty strings in the PDF | Accepted exactly as given. Unused settings are not converted to other types. |

See [the contract notes](docs/CONTRACT.md) for precise response shapes and source references. Matching these supplied success examples does **not** establish every production behavior. In particular, application-side verification using HDB's public key cannot validate this mock's JWTs.

## Mock behavior and configuration

Basic auth accepts any non-empty username/password. Create requires the documented gateway headers, a valid unexpired JWT issued by this running mock, matching `sourceCode`/`source_system`, and non-empty body username/password. Gateway credential values are not checked against HDB; existing values may be retained for local testing. No source-document secrets are embedded in this project.

JWTs are RS256-signed using an in-memory key generated at startup and expire in 3,600 seconds. **Storage remains in memory: no database is used.** Documents, signing links, pending jobs, received callbacks and token validity reset on restart. Repeating create produces a new document; IRN-based idempotency is not specified by the documents.

The callback returns the uploaded PDF unchanged in Base64 `files`, plus a generated **mock** audit PDF in `auditTrail`. It performs no Aadhaar verification, digital signature, stamping, notification, redirect, photo capture or location capture. All invitees are simulated as successful. Signing order and other advanced request options are accepted but not implemented. Failed callback delivery is visible in the signing page and logs; after retries are exhausted, create a new request to test again.

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `9091` | Server port |
| `BIND_ADDRESS` | `127.0.0.1` | Set to `0.0.0.0` when intentionally exposing from a container or another host |
| `MOCK_PUBLIC_BASE_URL` | `http://localhost:9091` | Address reachable by the browser; used in generated signing links. Update when changing port/host or using a proxy prefix. |
| `MOCK_AUTO_COMPLETE` | `false` | Set true to automatically complete all invitees without opening/clicking the signing page |
| `MOCK_CALLBACK_ENABLED` | `true` | Send outbound callbacks; set false for polling-only tests |
| `MOCK_DOCUMENT_DETAILS_ENABLED` | `true` | Enable the synchronous Get Document Detail route |
| `MOCK_DOCUMENT_DETAILS_REQUIRE_BEARER` | `false` | Optionally require the mock's Bearer token for details; API key is always required |
| `MOCK_COMPLETION_DELAY` | `10s` | Delay after create, used only when automatic completion is enabled |
| `MOCK_CALLBACK_ATTEMPTS` | `3` | Total attempts, including the first; maximum 10 |
| `MOCK_CALLBACK_RETRY_DELAY` | `2s` | Delay between unsuccessful attempts |
| `MOCK_CALLBACK_TIMEOUT` | `5s` | HTTP connect/request timeout |
| `MOCK_CALLBACK_AUTHORIZATION` | empty | Optional Authorization header for your application's callback receiver |

The dummy page (`GET/POST /sign/{token}`), PDF download (`GET /sign/{token}/document`), read-only monitoring (`GET /mock/esign-requests`), built-in callback receiver/inbox (`/mock/callback`, `/mock/callbacks`, `/mock/callbacks/{documentId}`) and Swagger/OpenAPI routes are local conveniences, not HDB provider APIs. There are no legacy webhook-receiver aliases, resend or reactivate APIs.

## Verification

```sh
mvn test
```

Contract tests load the Spring MVC application, compare success response keys/types with sanitized source fixtures, and check token expiry, callback correlation, retries, multiple invitees, signing links and PDF download. Tests use an injected transport, including dispatch through the actual Spring receiver controller for the built-in callback flow; the optional smoke client checks actual HTTP delivery.

Tests also cover both details inputs, pending/partial/completed/expired status, lookup after failed callback delivery, polling-only configuration, monitoring/filtering/attempt metadata, local Swagger assets and OpenAPI response schemas. Receiver tests cover exact payload retention, duplicate delivery counts, malformed input, external URL routing and manual signing by default: neither create nor opening the page sends a callback. Real HTTP startup is blocked here by the sandbox's socket restriction (`java.net.SocketException: Operation not permitted`). Live callback delivery, TLS handshakes and browser interaction therefore require running the supplied smoke client/UI locally.

Current verification: **39 tests passed, zero failures/errors**, on Java 17. The executable JAR includes the Spring callback receiver, OpenAPI document and bundled Swagger UI assets. No database dependency or persistent store was added.

This workspace has a restricted network and cached Maven artifacts. The tested offline build commands are:

```sh
mvn -o -Dmaven-surefire-plugin.version=3.2.5 -Djunit-jupiter.version=5.10.5 \
  test org.apache.maven.plugins:maven-jar-plugin:3.4.2:jar \
  org.springframework.boot:spring-boot-maven-plugin:3.3.5:repackage
```

The offline packaging fallback uses a cached packaging plugin; the application's runtime dependencies remain Spring Boot 4.0.6. The normal build uses the Boot 4.0.6 plugin declared by the parent.
