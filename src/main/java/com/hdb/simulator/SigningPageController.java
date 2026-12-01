package com.hdb.simulator;

import java.net.URI;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/** Local browser helpers; these are not additional HDB provider APIs. */
@RestController
final class SigningPageController {
    private final SigningService signing;
    private final MockSettings settings;
    SigningPageController(SigningService signing, MockSettings settings) { this.signing = signing; this.settings = settings; }

    @GetMapping(value = "/sign/{token}", produces = "text/html;charset=UTF-8")
    ResponseEntity<String> page(@PathVariable String token) {
        var document = signing.find(token);
        var invitation = document.invitations.stream().filter(item -> item.token().equals(token)).findFirst().orElseThrow();
        String mode = settings.autoComplete()
                ? "Automatic completion is enabled. You can also complete this signing step now."
                : "Complete this signing step below.";
        mode += settings.callbackEnabled()
                ? " The callback is sent after every invitee has signed."
                : " Callbacks are disabled; your application can fetch the result with Get Document Detail.";
        String action = invitation.signed().get() ? "<p class=success>This signing step is complete.</p>"
                : "<form method=post><button type=submit>Complete mock signing</button></form>";
        String html = """
                <!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Mock eSign</title><style>
                body{font:16px/1.6 system-ui,sans-serif;background:#f3f6fa;color:#17263a;margin:0;padding:40px 16px}
                main{max-width:680px;margin:auto;background:white;padding:32px;border-radius:16px;box-shadow:0 4px 20px #17263a12}
                h1{margin-top:0}p{overflow-wrap:anywhere}.tag{color:#765000;background:#fff1c2;padding:4px 12px;border-radius:20px}
                button{background:#174e85;color:white;border:0;border-radius:8px;padding:12px 18px;font:inherit;cursor:pointer}
                a{color:#174e85}.success{color:#137044}small{color:#576478}</style>
                <main><span class="tag">Integration test</span><h1>Mock eSign</h1>
                <p>Hello, %s</p><p><strong>Document:</strong> %s<br><strong>IRN:</strong> %s</p>
                <p>%s</p>%s<p><strong>Callback:</strong> %s</p>
                <p><a href="%s/document">Download document</a> · <a href="%s">Refresh status</a></p>
                <small>This is a test page. The PDF is returned unchanged; no Aadhaar authentication, stamping or legal signature is performed.</small>
                </main></html>
                """.formatted(escape(invitation.person().name()), escape(document.request.fileName()), escape(document.request.irn()),
                        mode, action, escape(document.callbackState()), escape(invitation.url()), escape(invitation.url()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(html);
    }

    @PostMapping("/sign/{token}")
    ResponseEntity<Void> complete(@PathVariable String token) {
        signing.sign(token);
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(settings.publicBaseUrl() + "/sign/" + token)).build();
    }

    @GetMapping(value = "/sign/{token}/document", produces = "application/pdf")
    ResponseEntity<byte[]> download(@PathVariable String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "attachment; filename=mock-document.pdf")
                .body(signing.find(token).request.pdf());
    }

    private String escape(String text) { return HtmlUtils.htmlEscape(text); }
}
