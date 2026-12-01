#!/usr/bin/env python3
"""HTTP client check of the Spring app, including its built-in callback receiver. No Python server is started."""
import argparse
import base64
import json
import ssl
import time
import urllib.request
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:9091")
    parser.add_argument("--wait-for-auto", action="store_true", help="Start Spring with MOCK_AUTO_COMPLETE=true; wait instead of clicking")
    parser.add_argument("--polling-only", action="store_true", help="Start Spring with MOCK_CALLBACK_ENABLED=false; check results without callbacks")
    parser.add_argument("--ca-file", help="Optional CA PEM file for testing a trusted local HTTPS certificate")
    parser.add_argument("--timeout", type=int, default=30)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    base_url = args.base_url.rstrip("/")
    tls = ssl.create_default_context(cafile=args.ca_file)

    def call(url, body=None, headers=None):
        encoded = None if body is None else json.dumps(body).encode()
        actual_headers = dict(headers or {})
        if encoded is not None:
            actual_headers["Content-Type"] = "application/json"
        with urllib.request.urlopen(urllib.request.Request(url, encoded, actual_headers), timeout=10, context=tls) as response:
            return response.read()

    spec = json.loads(call(base_url + "/v3/api-docs"))
    assert spec["openapi"] == "3.0.3"
    assert "/Leegality_GetDocumentDetail/1.0/getDocumentDetail" in spec["paths"]
    assert "/mock/callback" in spec["paths"]
    assert b"SwaggerUIBundle" in call(base_url + "/swagger-ui/index.html")
    token = json.loads(call(base_url + "/gateway/security/getJsonWebToken",
                           {"claimsSet": {"sourceCode": "Payout"}},
                           {"Authorization": "Basic " + base64.b64encode(b"mock-user:mock-password").decode()}))
    assert set(token) == {"expiresIn", "tokenType", "accessToken"}
    request = json.loads((root / "examples/create-request.json").read_text())
    request["webhookurl"] = base_url + "/mock/callback"
    if args.polling_only:
        request.pop("webhookurl")
    for invitee in request["estamp_request"]["invitees"]:
        invitee["webhook"]["success"] = base_url + "/mock/callback"
        invitee["webhook"]["failure"] = base_url + "/mock/callback"
    created = json.loads(call(base_url + "/Estamp_Leegality/1.0/eStampLeegality", request,
                              {"Authorization": "Bearer " + token["accessToken"], "sourceCode": "Payout",
                               "x-Gateway-APIKey": "mock-key", "client_id": "mock-client", "client_secret": "mock-secret"}))
    details = created["eStampLeegalityAPIResponse"]["messageBody"]["responseDetails"]
    assert details["success"] == "true"
    lookup = json.loads((root / "examples/get-document-detail-request.json").read_text())
    lookup["leegalityGetDocumentDetailAPIRequest"]["messageBody"]["documentid"] = details["documentId"]

    def fetch_details():
        value = json.loads(call(base_url + "/Leegality_GetDocumentDetail/1.0/getDocumentDetail", lookup,
                                {"x-Gateway-APIKey": "mock-key", "Authorization": "Bearer " + token["accessToken"]}))
        envelope = value["leegalityGetDocumentDetailAPIResponse"]
        assert envelope["messageHeader"] == lookup["leegalityGetDocumentDetailAPIRequest"]["messageHeader"]
        result = envelope["messageBody"]["responseDetails"]
        assert result["documentid"] == details["documentId"]
        assert result["application_id"] == details["application_id"]
        assert result["success"] is True
        return result["data"]["data"]

    fetch_details()
    for invitation in details["invitation_detail"]:
        sign_url = invitation["signUrl"]
        assert b"Mock eSign" in call(sign_url)
        assert call(sign_url + "/document") == base64.b64decode(request["estamp_request"]["file"]["file"])
        if not args.wait_for_auto:
            call(sign_url, {})

    deadline = time.monotonic() + args.timeout
    expected = "ESIGNED" if args.polling_only else "CALLBACK_ACKNOWLEDGED"
    while True:
        rows = json.loads(call(base_url + "/mock/esign-requests"))["requests"]
        monitored = next(item for item in rows if item["documentId"] == details["documentId"])
        if monitored["status"] == expected:
            break
        if monitored["status"] in {"CALLBACK_FAILED", "CALLBACK_INTERRUPTED", "EXPIRED"}:
            raise AssertionError(f"Flow failed: {monitored['status']}; {monitored['callback']['message']}")
        if time.monotonic() >= deadline:
            raise TimeoutError(f"Expected {expected}; got {monitored['status']}. --wait-for-auto requires MOCK_AUTO_COMPLETE=true.")
        time.sleep(0.1)

    data = fetch_details()
    if not args.polling_only:
        callback = json.loads(call(base_url + "/mock/callbacks/" + details["documentId"]))
        envelope = callback["leegalityGetDocumentDetailAPIResponse"]
        result = envelope["messageBody"]["responseDetails"]
        assert result["documentid"] == result["data"]["data"]["documentId"] == details["documentId"]
        assert result["application_id"] == details["application_id"]
        assert result["success"] is True
        assert envelope["messageBody"]["responseStatus"] == "ok"
        assert result["data"]["data"] == data
        assert monitored["callback"]["lastHttpStatus"] == 204
        inbox = json.loads(call(base_url + "/mock/callbacks"))
        receipt = next(item for item in inbox["callbacks"] if item["documentId"] == details["documentId"])
        assert receipt["deliveries"] >= 1
    else:
        assert monitored["callback"]["status"] == "DISABLED"
        assert monitored["callback"]["attempts"] == 0
    assert data["irn"] == request["estamp_request"]["irn"]
    assert all(item["signed"] for item in data["requests"])
    assert data["requests"][0]["signUrl"] == details["invitation_detail"][0]["signUrl"]
    assert data["files"][0] == request["estamp_request"]["file"]["file"]
    assert base64.b64decode(data["auditTrail"]).startswith(b"%PDF-")
    suffix = "polling-only result" if args.polling_only else "HTTP callback to Spring receiver and matching polled result"
    print("PASS: Swagger -> token -> create -> signing -> PDF download -> " + suffix)


if __name__ == "__main__":
    main()
