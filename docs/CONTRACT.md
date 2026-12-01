# Supplied success contracts

These three source documents define the success contracts:

1. `ACT21 E-sign API_Leegality_Latest_231126.pdf`: token on page 1; create headers on page 1, request beginning on page 2 and ending on pages 164–165; create response on page 165.
2. `Webhook Response.odt`: one JSON response in `content.xml`; no method, endpoint, request or acknowledgement definition. The user confirmed that this response is to be sent to the create request's `webhookurl`.
3. `HDBFS_HDB_EStampLeegality API_UD_V1.7 (1) (2).odt`: section 3.3 specifies the Get Document Detail method, URL, headers and request. Its response is embedded in `Object 2/content.xml` and is exactly equal, after JSON parsing, to the standalone Webhook Response document. Only the details section and relevant compatibility notes are used; older create/webhook formats do not replace the selected contracts above.

Source hashes are recorded in `src/test/resources/contracts/sources.json`. The success fixtures were extracted from those documents and sanitized. Original credentials, customer names, phone numbers and PDF content are not copied.

## 1. Token

`POST /gateway/security/getJsonWebToken`, with HTTP Basic authentication and JSON body:

```json
{"claimsSet":{"sourceCode":"Payout"}}
```

Response, HTTP 200:

```json
{"expiresIn":3600,"tokenType":"Bearer","accessToken":"<RS256 JWT>"}
```

The sample JWT's header is `alg: RS256`, `kid: hdbsupport`; its claims include `sub: sys:defaultApplication`, `sourceCode: Payout`, `aud: [sys:defaultApplication, uat]`, `iss: JWTIssuer`, numeric `iat` and `exp`. The mock follows these claims with its own signing key.

## 2. Create

`POST /Estamp_Leegality/1.0/eStampLeegality`. Headers: `x-Gateway-APIKey`, `client_id`, `client_secret`, `sourceCode`, `Authorization: Bearer <accessToken>`, `Content-Type: application/json`.

Request is unwrapped, with `source_system`, `username`, `password`, `webhookurl`, `estamp_request`. The full field structure is in `examples/create-request.json`. The mock consumes the source, webhook URL, PDF, IRN, folder ID, expiry days and invitee identity/signature type. Other supplied options are accepted without implementing their production behavior. The field list is based on an example, not a comprehensive required/optional schema.

Response, HTTP 200:

```json
{
  "eStampLeegalityAPIResponse": {
    "messageHeader": {
      "source": "Payout",
      "transactionId": "<request IRN>",
      "dateTimeStamp": "2026-12-01T13:30:00.0000"
    },
    "messageBody": {
      "responseDetails": {
        "application_id": "<generated application ID>",
        "status_code": "1",
        "description": "Success",
        "success": "true",
        "documentId": "<generated document ID>",
        "invitation_detail": [{
          "name": "<invitee name>",
          "email": "<invitee email>",
          "phone": "<invitee phone>",
          "signUrl": "http://localhost:9091/sign/<invitation UUID>",
          "active": true,
          "expiryDate": "2026-12-02T18:29:59Z"
        }]
      },
      "responseStatus": "Ok"
    }
  }
}
```

## 3. Outbound callback

`POST <webhookurl>` with `Content-Type: application/json`. This is sent by the mock, not called by your application. The application's handler should acknowledge with HTTP 2xx. The request body has the following exact ODT structure:

```json
{
  "leegalityGetDocumentDetailAPIResponse": {
    "messageHeader": {
      "source": "ServiceBus",
      "transactionId": "<generated transaction ID>",
      "dateTimeStamp": "13:30:00:00:00:00"
    },
    "messageBody": {
      "responseDetails": {
        "application_id": "<same application ID as create>",
        "documentid": "<same document ID as create>",
        "description": "Success",
        "success": true,
        "data": {
          "data": {
            "auditTrail": "<Base64 mock audit PDF>",
            "documentId": "<same document ID as create>",
            "irn": "<request IRN>",
            "folderId": null,
            "requests": [{
              "active": true,
              "email": "<invitee email>",
              "expired": false,
              "expiryDate": "02-12-2026 23:59:59",
              "name": "<invitee name>",
              "phone": "<invitee phone>",
              "rejected": false,
              "signType": "AADHAAR",
              "signUrl": "http://localhost:9091/sign/<same invitation UUID>",
              "signed": true
            }],
            "files": ["<Base64 original uploaded PDF>"],
            "signers": [{
              "name": "<invitee name>",
              "pincode": "000000",
              "state": "Mock State",
              "title": "0000"
            }]
          },
          "messages": [],
          "status": 1
        }
      },
      "responseStatus": "ok"
    }
  }
}
```

There is no `status_code`, `error`, download URL or `$rootValue` object in the new callback example. `requests` is an array. `files` and `auditTrail` are Base64 PDF strings, not HTTP URLs. The download route on the dummy signing page is a local testing convenience and is never inserted into this callback.

The ODT line-wraps its very long Base64 JSON strings. Its logical JSON was extracted allowing those literal line breaks, then written as valid JSON for the sanitized fixture. Runtime output uses unwrapped Base64 strings.

Array counts and dynamic values are not treated as constants: the source `signers` list has 13 duplicate objects but the mock uses one per invitee. The source date, expiry and identity metadata are unrelated historical example values; the mock correlates its generated response to the submitted request. See the discrepancy table in `README.md` for all assumptions.

## 4. Get Document Detail (synchronous)

`POST /Leegality_GetDocumentDetail/1.0/getDocumentDetail`, with `Content-Type: application/json` and `x-Gateway-APIKey`. The endpoint's header list does not include create's other gateway headers. Optional Bearer validation is configurable because the same document's general error section mentions a missing token without specifying affected routes.

The concrete request example is:

```json
{
  "leegalityGetDocumentDetailAPIRequest": {
    "messageHeader": {"source": "ServiceBus", "transactionId": "5454543", "dateTimeStamp": "11:12:13:00:00:00"},
    "messageBody": {"documentid": "DOCUMENT_ID_FROM_CREATE"}
  }
}
```

The contradictory input table lists these four mandatory strings; the mock accepts them as an alternative on the same route:

```json
{"source_system":"Payout","username":"mock-user","password":"mock-password","documentid":"DOCUMENT_ID_FROM_CREATE"}
```

The output uses the identical `leegalityGetDocumentDetailAPIResponse` structure shown in section 3 above. The wrapped request's three header strings are echoed, matching the concrete request/response examples. The flat request has no header; its response uses generated mock header values. The output table lists `status_code`, snake-case file/signature fields and extra identity fields that are absent from the embedded example; those fields are not added to the selected response.

Lookup reads the existing create/signing state. It does not complete signing, create another document, enqueue/retry a callback or depend on callback success. An unknown `documentid` returns a mock-specific 404. Repeated reads preserve document, application and invitation IDs. Both callback delivery and the details route can be independently disabled.

Only signed-success output was supplied. These additional polling behaviors are useful simulation choices, **not verified HDB response examples**:

| State | `requests[]` values | Audit and signers |
| --- | --- | --- |
| Pending | `signed:false`, `active:true`, `expired:false` | `auditTrail:""`, `signers:[]` |
| Partially signed | Each invitee has its own `signed` value | Empty audit; one synthetic signer entry per completed invitee |
| Completed | `signed:true`, `active:true`, `expired:false`, as in the supplied example | Base64 mock audit and synthetic signer entries |
| Unsigned invitation past expiry | `signed:false`, `active:false`, `expired:true` | No completion callback; document remains queryable |

`success:true` and `data.status:1` mean lookup succeeded, including while signing is pending. Inspect `requests[].signed` for signing completion. The original PDF remains in `files` throughout. Completed signing does not become incomplete when a later lookup occurs after its invitation expiry. Expiry and real signed-file availability need confirmation against the provider if the application relies on these edge cases.

## 5. OpenAPI and Swagger UI

`GET /v3/api-docs` serves OpenAPI 3.0.3. `/swagger-ui/index.html` serves bundled Swagger UI; `/swagger-ui.html` redirects there. Documentation includes the three provider operations, an OpenAPI callback attached to create at `{$request.body#/webhookurl}`, and separately tagged local signing/download, monitoring and callback receiver helpers. Configured server URLs, signing mode, disabled operations and optional details Bearer authentication are reflected at runtime. The create example points its callback URLs to the configured public base URL plus `/mock/callback`. The schema distinguishes string create success from boolean details/callback success.

The generator uses sanitized examples and explicit mock validation requirements. It does not infer authoritative required/optional vendor rules from the examples. Generation follows [OpenAPI 3.0.3](https://spec.openapis.org/oas/v3.0.3.html); bundled UI setup follows the [Swagger UI configuration documentation](https://swagger.io/docs/open-source-tools/swagger-ui/usage/configuration/).

## 6. Mock request monitoring

`GET /mock/esign-requests` is a mock-only read endpoint, independent of the three provider APIs and of the details-enabled switch. It returns `total`, `count`, and newest-first `requests`. Optional `?status=<overall status>` filters rows without changing `total`; unknown or blank filter values return the mock's HTTP 400 error body. No authentication is required. Responses use `Cache-Control: no-store`.

Rows expose document/application identifiers, IRN, filename, signing progress/counts, UTC timestamps and an immutable snapshot of callback delivery metadata. No PDF bytes, credentials or full callback bodies are included. Source JSON structures for token/create/details/callback remain unchanged.

`callback.status: ACKNOWLEDGED` and overall `status: CALLBACK_ACKNOWLEDGED` are only set after an HTTP 2xx response from the receiver. A request still being sent has `SENDING` / `CALLBACK_IN_PROGRESS` and no acknowledgement timestamp. Failed or interrupted attempts cannot be labelled acknowledged. During a new attempt, `lastHttpStatus` can still show the preceding response until the current result is known; transport exceptions have no HTTP response code. `nextAttemptAt` is populated for queued/retrying delivery, then cleared once sending or terminal. `attempts` counts started attempts, not just successful deliveries.

This monitor never initiates signing, callbacks or retries. Completed signing is reported separately from callback success; callbacks disabled for polling-only mode stay `DISABLED` with zero attempts. In-memory history resets on restart. Status values and examples are listed in README and the Swagger **Mock monitoring** section.

## 7. Built-in callback receiver and signing trigger

`POST /mock/callback` receives the existing `leegalityGetDocumentDetailAPIResponse` JSON inside the same Spring application and returns HTTP **204** with no body. This is a local stand-in for your application's receiver, not another HDB API. It requires non-empty string `responseDetails.documentid`, `application_id`, `data.data.documentId` and `data.data.irn`, with matching outer/inner document IDs. Invalid payloads use the mock's HTTP 400 error body. No authentication is required.

`GET /mock/callbacks` returns `{totalDocuments, totalDeliveries, callbacks}`. Each summary contains `documentId`, `applicationId`, `irn`, `deliveries`, `firstReceivedAt` and `lastReceivedAt`. Times are UTC ISO-8601; summaries sort by most recent receipt first. `GET /mock/callbacks/{documentId}` returns the latest received body unchanged as JSON, or mock HTTP 404 if none has arrived. Both lookups set `Cache-Control: no-store`. Repeated deliveries increment the count and replace the latest payload. Storage is in memory and resets on restart. Receipts are independent of signing state: directly POSTing a payload here neither signs a document nor marks the outgoing delivery acknowledged.

Examples now use `webhookurl: "http://localhost:9091/mock/callback"`. The dispatcher still uses a real HTTP POST to that URL and records acknowledgement only after a 2xx response. A different supplied `webhookurl` is honored exactly and is never redirected into the local inbox.

Signing defaults to **manual** (`MOCK_AUTO_COMPLETE=false`). Create and `GET /sign/{token}` do not complete signing or send callbacks; `POST /sign/{token}` (the page's Complete mock signing button) completes an invitee. A callback is scheduled only after all invitees complete. `MOCK_AUTO_COMPLETE=true` opts into completion after `MOCK_COMPLETION_DELAY` (10 seconds by default), including when the page has never been opened. These timings and triggers are mock behavior, not verified provider rules.
