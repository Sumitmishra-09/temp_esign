# HDB / Leegality compatibility audit

## Result

The mock matches the supplied **HDB gateway success-message shapes** for token, create and completed Get Document Detail, and sends the user-confirmed callback body. It does **not** establish complete production equivalence or guarantee that an unseen application will work after changing only a hostname. No live HDB calls or application-side integration tests were performed.

This is the HDB gateway contract wrapping Leegality. It is not an implementation of every direct Leegality API. The original standalone application is not used by this project.

## Verified against supplied documents

| Operation | Method/path | Contract evidence |
| --- | --- | --- |
| Token | `POST /gateway/security/getJsonWebToken` | PDF p.1: Basic auth, `claimsSet.sourceCode`, numeric `expiresIn`, string `tokenType` and `accessToken` |
| Create | `POST /Estamp_Leegality/1.0/eStampLeegality` | PDF pp.1–2, 164–165: headers, unwrapped request, wrapped response, string `success`/`status_code`, `responseStatus:"Ok"` |
| Get Document Detail | `POST /Leegality_GetDocumentDetail/1.0/getDocumentDetail` | v1.7 ODT section 3.3 and embedded Object 2: wrapped request/response, boolean `success`, `documentid` versus `documentId`, array `requests`, string `irn`, nested `data.data`, `responseStatus:"ok"` |
| Callback | `POST` to supplied top-level `webhookurl` | Body from Webhook Response.odt; delivery direction confirmed by the user. Callback headers/acknowledgements/timing are not established by that document. |

Source hashes are recorded alongside sanitized test fixtures. Tests assert exact response object keys, JSON types, fixed success values, cross-operation IDs and unchanged PDF content. They also check that fetching details has no signing/callback side effects. Array lengths and generated data are dynamic; thirteen duplicate source signer entries are not reproduced as a fixed count.

## What changing the URL can accomplish

Keep the three paths, POST methods and documented request structures. Configure the application's provider base URL for the environment:

| Environment | Base URL |
| --- | --- |
| Local mock default | `http://localhost:9091` |
| Mock with optional HTTPS profile | `https://your-mock-host:5443` |
| Documented HDB UAT | `https://utssag.hdbfssupport.com:5443` |

For a literal **hostname-only** substitution, the mock must expose HTTPS on the same port, its certificate must cover the mock hostname and be trusted by the application, and network access must be available. The `hdb-https` profile accepts a supplied keystore for this purpose; it does not impersonate HDB's certificate. Production URLs/credentials must be supplied by HDB; the ODT leaves production details unspecified.

Set `MOCK_PUBLIC_BASE_URL` to the reachable mock origin so returned `signUrl` values point to it. The client should follow returned signing URLs. Its callback receiver remains its own application URL. Existing non-empty gateway credential values can be retained while testing the mock; actual HDB validates its issued credentials. A new token must be obtained from the selected environment.

## Remaining differences and source conflicts

| Area | Current behavior / limitation |
| --- | --- |
| Details request | Wrapped example and flat credential table disagree. Both inputs are accepted; response follows the embedded wrapped example. The flat-output header is an assumption. Confirm the actual request used by the application's HDB integration. |
| Details output table | Lists `status_code`, `audit_trail`, `document_id`, `sign_type`, `sign_url` and extra identity fields absent/differently cased in the embedded JSON. The embedded JSON is the selected success contract. |
| Details authentication | Endpoint lists API key only; general error table mentions missing token. Optional `MOCK_DOCUMENT_DETAILS_REQUIRE_BEARER=true` enables token checks without requiring create-only headers. |
| Callback identity | New standalone callback sample is exactly the original details response. The older ODT's webhook example has a different shape. User confirmation selects the new wrapper for this mock; a real HDB callback capture is still needed to verify the provider's actual callback body and authentication. |
| Other create contract | Older ODT create output is flat/boolean; newer PDF output is wrapped/string. This project follows the explicitly selected newer PDF. |
| JWT validation | Mock tokens use a generated local RS256 key with the sample claims. Clients validating against HDB's public key or pinning certificates require test-environment trust configuration; changing a hostname alone is insufficient. |
| Error responses | Original ODT contains HTTP codes and a placeholder `sampleAPIResponse` template, not complete operation-specific error bodies. Mock errors use `mockError`; failure-path parity is not claimed. |
| Signing semantics | Manual signing is the default: callback follows completion by all invitees on the dummy page. Automatic signing without opening the page is opt-in via `MOCK_AUTO_COMPLETE=true`. No Aadhaar authentication, cryptographic signing, stamping, photo/location capture or real notifications. PDF bytes remain unchanged. Advanced request settings and signing order are accepted but not simulated. |
| Polling states | Pending/partial/expired results are inferred mock behavior; only completed-success provider output was supplied. |
| Identity and dates | Synthetic signer metadata; one signer per invitee; historical sample dates replaced. Callback timestamp format and signer cardinality rules are undocumented. Wrapped details header values are echoed. |
| Persistence | In-memory storage by user preference. Documents, links, signing jobs, callback inbox and tokens reset on restart. No database is included. |
| Extra APIs | Resend/reactivate, provider webhook-receiver aliases and direct Leegality APIs are outside this application's scope. UI/download/Swagger, `GET /mock/esign-requests` and built-in callback receiver/inbox routes are local conveniences. `/mock/callback` acknowledges with HTTP 204; this does not establish the real application's callback acknowledgement contract. |

## Verification boundary

Spring MVC tests run without opening network sockets and inject callback transport. Built-in receiver tests dispatch the outgoing JSON through the Spring controller and check its 204 acknowledgement, retained payload, duplicates and validation. Tests verify manual completion by default, external callback URL routing, serialization, authentication controls, state transitions, Swagger assets and OpenAPI response shapes. These are meaningful local contract checks, not a live provider certification.

The sandbox blocks socket binding, so real HTTP callbacks, browser behavior and HTTPS handshakes could not be verified here. `scripts/smoke.py` is an optional HTTP client that exercises all three APIs, signing/download and actual callback delivery to the receiver inside Spring when run locally. It does not start a Python server. `--polling-only` tests with callbacks disabled; `--wait-for-auto` requires starting Spring with `MOCK_AUTO_COMPLETE=true`. For final client compatibility, run the application's unchanged integration against this mock, then compare sanitized HDB UAT exchanges for the success and error cases it consumes.
