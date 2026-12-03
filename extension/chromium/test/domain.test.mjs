import test from "node:test";
import assert from "node:assert/strict";
import { domainOf, registrableDomain } from "../domain.js";

test("reduces to the registrable domain with the public suffix list", () => {
  assert.equal(registrableDomain("www.example.com"), "example.com");
  assert.equal(registrableDomain("a.b.example.co.uk"), "example.co.uk");
  assert.equal(registrableDomain("deep.sub.example.com.au"), "example.com.au");
  assert.equal(registrableDomain("example.com"), "example.com");
  assert.equal(registrableDomain("user.github.io"), "github.io", "private suffixes are not boundaries: coarser is more private");
  assert.equal(registrableDomain("www.ck"), "www.ck", "exception rule");
  assert.equal(registrableDomain("a.b.ck"), "a.b.ck", "wildcard rule *.ck makes b.ck the suffix");
});

test("a bare suffix or single label has no registrable domain", () => {
  assert.equal(registrableDomain("com"), null);
  assert.equal(registrableDomain("co.uk"), null);
  assert.equal(registrableDomain("localhost"), null);
});

test("only the domain survives: paths, queries, ports, credentials and fragments are gone", () => {
  const r = domainOf("https://user:secret@www.bank.example.com:8443/accounts/12345/statement.pdf?token=abc123&q=x#frag");
  assert.deepEqual(r, { domain: "example.com", reason: "ok" });
  assert.doesNotMatch(JSON.stringify(r), /secret|accounts|12345|token|abc123|8443|frag|bank/);
});

test("non-web, private-looking and address-only pages are never reported as a domain", () => {
  for (const u of ["chrome://settings", "chrome-extension://abc/page.html", "file:///home/u/doc.pdf", "about:blank",
    "view-source:https://example.com", "data:text/html,hi", "javascript:alert(1)", "ftp://example.com/x", "", "not a url"]) {
    assert.equal(domainOf(u).domain, null, u);
  }
  assert.equal(domainOf("http://192.168.0.10/admin").reason, "ip-address");
  assert.equal(domainOf("http://[::1]:3000/").reason, "ip-address");
  assert.equal(domainOf("http://localhost:3000/").reason, "no-registrable-domain");
});

test("internationalized hosts arrive as punycode and reduce the same way", () => {
  assert.equal(domainOf("https://www.bücher.example/x").domain, "xn--bcher-kva.example");
});
