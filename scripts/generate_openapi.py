#!/usr/bin/env python3
"""Generate the contract-first OpenAPI document from sanitized source examples.

Run after changing an API example/schema. The runtime only serves the generated JSON;
Python and the source documents are not required to run the application.
"""
import copy
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def read(relative):
    return json.loads((ROOT / relative).read_text())


def infer(value, response=False):
    if value is None:
        return {"nullable": True, "description": "The supplied example is null; no other shape is specified."}
    if isinstance(value, bool):
        return {"type": "boolean"}
    if isinstance(value, str):
        return {"type": "string"}
    if isinstance(value, (int, float)):
        return {"type": "integer" if isinstance(value, int) else "number"}
    if isinstance(value, list):
        return {"type": "array", "items": infer(value[0], response) if value else {}}
    result = {"type": "object", "properties": {key: infer(item, response) for key, item in value.items()}}
    if response:
        result.update(required=list(value), additionalProperties=False)
    return result


def ref(name):
    return {"$ref": f"#/components/schemas/{name}"}


def content(schema, example=None):
    value = {"schema": schema}
    if example is not None:
        value["example"] = example
    return {"application/json": value}


def response(schema, description="Successful mock response", example=None):
    return {"description": description, "content": content(ref(schema), example)}


def error(code):
    return response("MockError", f"HTTP {code}: mock-specific error; provider error body not established")


def main():
    create_request = read("examples/create-request.json")
    wrapped_request = read("examples/get-document-detail-request.json")
    flat_request = read("examples/get-document-detail-flat-request.json")
    create_response = read("src/test/resources/contracts/create-response.json")
    details_response = read("src/test/resources/contracts/document-details-response.json")
    detail_data = details_response["leegalityGetDocumentDetailAPIResponse"]["messageBody"]["responseDetails"]["data"]["data"]
    detail_data["signers"] = detail_data["signers"][:1]
    token_request = read("examples/token-request.json")
    token_response = read("src/test/resources/contracts/token-response.json")
    examples = {"TokenRequest": token_request, "TokenResponse": token_response,
                "CreateRequest": create_request, "CreateResponse": create_response,
                "DocumentDetailsWrappedRequest": wrapped_request, "DocumentDetailsFlatRequest": flat_request,
                "DocumentDetailsResponse": details_response}
    schemas = {name: infer(value, name.endswith("Response")) for name, value in examples.items()}
    schemas["TokenRequest"]["required"] = ["claimsSet"]
    schemas["TokenRequest"]["properties"]["claimsSet"]["required"] = ["sourceCode"]
    schemas["TokenResponse"]["properties"]["tokenType"]["enum"] = ["Bearer"]
    schemas["TokenResponse"]["properties"]["accessToken"]["description"] = "RS256 token signed by this mock; expires in 3600 seconds."
    create = schemas["CreateRequest"]
    create["required"] = ["source_system", "username", "password", "webhookurl", "estamp_request"]
    create["properties"]["password"]["format"] = "password"
    create["properties"]["webhookurl"].update(format="uri", description="Outbound callback destination; optional only when mock callbacks are disabled.")
    estamp = create["properties"]["estamp_request"]
    estamp["required"] = ["file", "invitees", "irn", "folderId", "expiryDays"]
    estamp["properties"]["folderId"]["nullable"] = True
    estamp["properties"]["expiryDays"].update(minimum=1, maximum=3650)
    file = estamp["properties"]["file"]
    file["required"] = ["name", "file"]
    file["properties"]["file"].update(format="byte", description="Base64 PDF. The mock returns these bytes unchanged.")
    people = estamp["properties"]["invitees"]
    people["minItems"] = 1
    people["items"]["required"] = ["name", "email", "phone", "signatures"]
    signatures = people["items"]["properties"]["signatures"]
    signatures["minItems"] = 1
    signatures["items"]["required"] = ["type"]
    create["description"] = "Full supplied PDF field structure. Required markers reflect this mock's validation, not an official comprehensive HDB schema. Advanced options are accepted without executing their production behavior."
    wrapped = schemas["DocumentDetailsWrappedRequest"]
    wrapped["required"] = ["leegalityGetDocumentDetailAPIRequest"]
    envelope = wrapped["properties"]["leegalityGetDocumentDetailAPIRequest"]
    envelope["required"] = ["messageHeader", "messageBody"]
    envelope["properties"]["messageHeader"]["required"] = ["source", "transactionId", "dateTimeStamp"]
    envelope["properties"]["messageBody"]["required"] = ["documentid"]
    flat = schemas["DocumentDetailsFlatRequest"]
    flat["required"] = ["source_system", "username", "password", "documentid"]
    flat["properties"]["password"]["format"] = "password"
    flat["description"] = "Compatibility input from the ODT field table, which conflicts with the wrapped request example. The response remains wrapped."
    result = schemas["CreateResponse"]["properties"]["eStampLeegalityAPIResponse"]["properties"]["messageBody"]["properties"]
    result["responseStatus"]["enum"] = ["Ok"]
    result["responseDetails"]["properties"]["success"]["enum"] = ["true"]
    result["responseDetails"]["properties"]["status_code"]["enum"] = ["1"]
    result = schemas["DocumentDetailsResponse"]["properties"]["leegalityGetDocumentDetailAPIResponse"]["properties"]["messageBody"]["properties"]
    result["responseStatus"]["enum"] = ["ok"]
    result["responseDetails"]["properties"]["success"]["enum"] = [True]
    details = result["responseDetails"]["properties"]["data"]["properties"]
    details["status"]["enum"] = [1]
    details["messages"]["maxItems"] = 0
    data = details["data"]["properties"]
    data["folderId"] = {"type": "string", "nullable": True}
    data["auditTrail"].update(format="byte", description="Base64 mock PDF after completion; empty string before completion.")
    data["files"]["items"]["format"] = "byte"
    data["signers"]["description"] = "One synthetic entry per signed invitee. ODT sample repeats a signer 13 times without a cardinality rule."
    schemas["DocumentDetailsResponse"]["description"] = "Also used as the outgoing callback body, as confirmed. Polling reflects current status; pending/partial/expired values are mock assumptions because only a signed-success example was provided."
    schemas["MockError"] = {"type": "object", "required": ["mockError"], "additionalProperties": False,
                            "properties": {"mockError": {"type": "string"}}}
    gateway = {"GatewayApiKey": []}
    create_auth = {"GatewayApiKey": [], "BearerAuth": [], "ClientId": [], "ClientSecret": []}
    token_path = "/gateway/security/getJsonWebToken"
    create_path = "/Estamp_Leegality/1.0/eStampLeegality"
    details_path = "/Leegality_GetDocumentDetail/1.0/getDocumentDetail"
    paths = {
        token_path: {"post": {"tags": ["HDB gateway"], "operationId": "getToken", "summary": "Get mock bearer token",
            "security": [{"BasicAuth": []}], "requestBody": {"required": True, "content": content(ref("TokenRequest"), token_request)},
            "responses": {"200": response("TokenResponse", example=token_response), "400": error(400), "401": error(401)}}},
        create_path: {"post": {"tags": ["HDB gateway"], "operationId": "createEsign", "summary": "Create eSign request",
            "description": "Returns local signing links. Signing is manual by default: open each signUrl and click Complete mock signing. The callback is posted after all invitees complete. Set MOCK_AUTO_COMPLETE=true to complete automatically after the configured delay. No real Aadhaar authentication or PDF signing occurs.",
            "security": [create_auth], "parameters": [{"name": "sourceCode", "in": "header", "required": True, "schema": {"type": "string"}, "example": "Payout"}],
            "requestBody": {"required": True, "content": content(ref("CreateRequest"), create_request)},
            "responses": {"200": response("CreateResponse", example=create_response), "400": error(400), "401": error(401)},
            "callbacks": {"signingCompleted": {"{$request.body#/webhookurl}": {"post": {
                "summary": "Mock sends the completed document to your application", "security": [],
                "description": "Outbound callback, not an inbound mock endpoint. Optional Authorization comes from MOCK_CALLBACK_AUTHORIZATION. Any 2xx acknowledges it; unsuccessful delivery is retried by mock configuration.",
                "requestBody": {"required": True, "content": content(ref("DocumentDetailsResponse"), details_response)},
                "responses": {"2XX": {"description": "Your application acknowledges delivery; response body is ignored"},
                              "default": {"description": "Mock retries delivery up to its configured limit"}}}}}}}},
        details_path: {"post": {"tags": ["HDB gateway"], "operationId": "getDocumentDetail", "summary": "Get current document signing state",
            "description": "Independent synchronous lookup by the documentId returned from create. Does not sign, send callbacks or wait for callback delivery. Wrapped input follows the ODT example; flat input follows its conflicting field table. Only API key is required by default. Optional Bearer validation is controlled by MOCK_DOCUMENT_DETAILS_REQUIRE_BEARER.",
            "security": [gateway], "requestBody": {"required": True, "content": {"application/json": {
                "schema": {"oneOf": [ref("DocumentDetailsWrappedRequest"), ref("DocumentDetailsFlatRequest")]},
                "examples": {"wrappedExample": {"summary": "Concrete ODT request example", "value": wrapped_request},
                             "flatTable": {"summary": "ODT input-table compatibility", "value": flat_request}}}}},
            "responses": {"200": response("DocumentDetailsResponse", example=details_response), "400": error(400), "401": error(401), "404": error(404)}}}
    }
    invitation = {"name": "token", "in": "path", "required": True, "schema": {"type": "string", "format": "uuid"},
                  "description": "Invitation UUID from the returned signUrl"}
    paths["/sign/{token}"] = {
        "parameters": [invitation],
        "get": {"tags": ["Local signing helpers"], "operationId": "viewSigningPage", "summary": "Open dummy signing page", "security": [],
                "responses": {"200": {"description": "Test signing page", "content": {"text/html": {"schema": {"type": "string"}}}}, "404": error(404)}},
        "post": {"tags": ["Local signing helpers"], "operationId": "completeSigning", "summary": "Complete this invitee's mock signing", "security": [],
                 "responses": {"303": {"description": "Redirect back to the signing page", "headers": {"Location": {"schema": {"type": "string", "format": "uri"}}}}, "404": error(404), "410": error(410)}}}
    paths["/sign/{token}/document"] = {"parameters": [copy.deepcopy(invitation)], "get": {
        "tags": ["Local signing helpers"], "operationId": "downloadDocument", "summary": "Download the unchanged uploaded PDF", "security": [],
        "responses": {"200": {"description": "Original uploaded PDF, not digitally signed", "content": {"application/pdf": {"schema": {"type": "string", "format": "binary"}}}}, "404": error(404)}}}
    request_statuses = ["PENDING_ESIGN", "PARTIALLY_SIGNED", "EXPIRED", "ESIGNED", "CALLBACK_PENDING",
                        "CALLBACK_IN_PROGRESS", "CALLBACK_RETRYING", "CALLBACK_ACKNOWLEDGED", "CALLBACK_FAILED", "CALLBACK_INTERRUPTED"]
    monitor_example = {"total": 1, "count": 1, "requests": [{
        "documentId": "MOCKDOCUMENT000000000000001", "applicationId": "011220261330000000001",
        "irn": "MOCK-APPLICATION-001", "fileName": "mock-agreement.pdf",
        "status": "CALLBACK_ACKNOWLEDGED", "signingStatus": "ESIGNED",
        "createdAt": "2026-12-01T08:00:00Z", "expiresAt": "2026-12-02T18:29:59Z", "completedAt": "2026-12-01T08:00:10Z",
        "inviteeCount": 1, "signedInviteeCount": 1,
        "callback": {"status": "ACKNOWLEDGED", "attempts": 1, "lastHttpStatus": 204,
                     "lastAttemptAt": "2026-12-01T08:00:10Z", "acknowledgedAt": "2026-12-01T08:00:10Z",
                     "nextAttemptAt": None, "lastError": None, "message": "Delivered (HTTP 204)"}}]}
    schemas["EsignRequestList"] = infer(monitor_example, response=True)
    monitor = schemas["EsignRequestList"]["properties"]["requests"]["items"]["properties"]
    monitor["status"]["enum"] = request_statuses
    monitor["signingStatus"]["enum"] = ["PENDING_ESIGN", "PARTIALLY_SIGNED", "ESIGNED", "EXPIRED"]
    for key in ["createdAt", "expiresAt", "completedAt"]:
        monitor[key]["format"] = "date-time"
    monitor["completedAt"]["nullable"] = True
    progress = monitor["callback"]["properties"]
    progress["status"]["enum"] = ["WAITING_FOR_ESIGN", "DISABLED", "QUEUED", "SENDING", "RETRYING", "ACKNOWLEDGED", "FAILED", "INTERRUPTED"]
    progress["attempts"]["minimum"] = 0
    progress["lastHttpStatus"]["nullable"] = True
    for key in ["lastAttemptAt", "acknowledgedAt", "nextAttemptAt"]:
        progress[key] = {"type": "string", "format": "date-time", "nullable": True}
    progress["lastError"] = {"type": "string", "nullable": True}
    progress["status"]["description"] = "ACKNOWLEDGED means the receiver returned HTTP 2xx, not proof that downstream business processing finished."
    schemas["EsignRequestList"]["properties"]["total"]["description"] = "All eSign requests in the current process, before filtering."
    schemas["EsignRequestList"]["properties"]["count"]["description"] = "Number of requests returned after filtering."
    paths["/mock/esign-requests"] = {"get": {
        "tags": ["Mock monitoring"], "operationId": "listEsignRequests", "summary": "List all eSign requests and delivery status",
        "description": "Read-only mock convenience, not a provider endpoint. Newest requests first. In-memory history resets on restart. Includes overall/signing status and callback attempts, latest HTTP response, acknowledgement/retry times and errors. Does not return PDF bytes, credentials or callback payloads; does not sign or retry callbacks.",
        "security": [], "parameters": [{"name": "status", "in": "query", "required": False,
            "schema": {"type": "string", "enum": request_statuses}, "description": "Optional exact overall status filter; omit for all requests."}],
        "responses": {"200": response("EsignRequestList", "Current in-memory request summaries", monitor_example), "400": error(400)}}}
    inbox_example = {"totalDocuments": 1, "totalDeliveries": 1, "callbacks": [{
        "documentId": "MOCKDOCUMENT000000000000001", "applicationId": "011220261330000000001",
        "irn": "MOCK-APPLICATION-001", "deliveries": 1,
        "firstReceivedAt": "2026-12-01T08:00:10Z", "lastReceivedAt": "2026-12-01T08:00:10Z"}]}
    schemas["CallbackInbox"] = infer(inbox_example, response=True)
    receipt = schemas["CallbackInbox"]["properties"]["callbacks"]["items"]["properties"]
    for key in ["firstReceivedAt", "lastReceivedAt"]:
        receipt[key]["format"] = "date-time"
    receipt["deliveries"]["minimum"] = 1
    paths["/mock/callback"] = {"post": {
        "tags": ["Mock callback receiver"], "operationId": "receiveMockCallback", "summary": "Receive a callback inside this Spring app",
        "description": "Local stand-in for your application's callback handler. Set create webhookurl to this endpoint to test with one Spring process. Stores the latest payload per document in memory, counts deliveries and returns HTTP 204. Does not complete signing or initiate callbacks. No authentication is required.",
        "security": [], "requestBody": {"required": True, "content": content(ref("DocumentDetailsResponse"), details_response)},
        "responses": {"204": {"description": "Callback stored and acknowledged; empty response body"}, "400": error(400)}}}
    paths["/mock/callbacks"] = {"get": {
        "tags": ["Mock callback receiver"], "operationId": "listReceivedCallbacks", "summary": "List received callback summaries",
        "description": "Newest received first. Counts include repeated deliveries. Metadata excludes PDF content; all receipts reset on restart. Only includes callbacks sent to the built-in receiver, not callbacks sent to your application.",
        "security": [], "responses": {"200": response("CallbackInbox", "Current in-memory callback inbox", inbox_example)}}}
    paths["/mock/callbacks/{documentId}"] = {"get": {
        "tags": ["Mock callback receiver"], "operationId": "getReceivedCallback", "summary": "View the latest received callback payload",
        "description": "Returns the original JSON body, including Base64 files and auditTrail. Returns 404 until this receiver has accepted a callback for the document.",
        "security": [], "parameters": [{"name": "documentId", "in": "path", "required": True, "schema": {"type": "string"}}],
        "responses": {"200": response("DocumentDetailsResponse", "Latest received callback body", details_response), "404": error(404)}}}
    schemes = {"BasicAuth": {"type": "http", "scheme": "basic", "description": "Any non-empty mock username/password"},
               "BearerAuth": {"type": "http", "scheme": "bearer", "bearerFormat": "JWT", "description": "accessToken from this running mock"}}
    for name, header in [("GatewayApiKey", "x-Gateway-APIKey"), ("ClientId", "client_id"), ("ClientSecret", "client_secret")]:
        schemes[name] = {"type": "apiKey", "in": "header", "name": header, "description": "Any non-empty value in the mock; real HDB requires valid issued credentials"}
    spec = {"openapi": "3.0.3", "info": {"title": "HDB eSign gateway mock", "version": "1.0.0",
        "description": "Three documented HDB gateway APIs plus an outbound callback. Based on supplied token/create PDF, v1.7 details ODT and Webhook Response.odt. Matches supplied success shapes; does not establish production parity for errors, pending states, authentication or signing. In-memory state resets on restart."},
        "servers": [{"url": "http://localhost:9091"}], "tags": [{"name": "HDB gateway"},
        {"name": "Local signing helpers", "description": "Testing conveniences, not HDB provider contracts"},
        {"name": "Mock monitoring", "description": "Read-only visibility into the mock's requests and callback delivery"},
        {"name": "Mock callback receiver", "description": "Callback receiver and inbox inside this Spring app; no separate server needed"}],
        "paths": paths, "components": {"securitySchemes": schemes, "schemas": schemas}}
    output = ROOT / "src/main/resources/openapi.json"
    output.write_text(json.dumps(spec, indent=2) + "\n")
    print(f"Generated {output.relative_to(ROOT)} ({len(paths)} paths, {len(schemas)} schemas)")


if __name__ == "__main__":
    main()
