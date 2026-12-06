import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const read = (relativePath: string) => readFileSync(new URL(relativePath, import.meta.url), "utf8");

test("portal Nginx configures security headers across public and noindex routes", () => {
  const nginx = read("../nginx.conf");
  assert.match(nginx, /add_header X-Content-Type-Options "nosniff" always;/);
  assert.match(nginx, /add_header X-Frame-Options "SAMEORIGIN" always;/);
  assert.match(nginx, /add_header Referrer-Policy "strict-origin-when-cross-origin" always;/);
  assert.match(nginx, /add_header Permissions-Policy "camera=\(self\), microphone=\(\), geolocation=\(\)" always;/);
  const noindexFallback = nginx.match(/location @noindex_spa\s*\{([\s\S]*?)\n    \}/);
  assert.ok(noindexFallback, "Expected @noindex_spa block");
  assert.match(noindexFallback[1], /X-Content-Type-Options/);
  assert.match(noindexFallback[1], /X-Frame-Options/);
});

test("public launch legal pages, links, and branding hygiene are present", () => {
  const tos = read("../public/terms-of-service/index.html");
  const privacy = read("../public/privacy-policy/index.html");
  const authScreen = read("../src/AuthScreen.tsx");
  const adminAuthScreen = read("../src/PlatformAdminAuthScreen.tsx");
  const landing = read("../src/PublicLandingPage.tsx");

  assert.match(tos, /Terms of Service/);
  assert.match(tos, /__SMARTPRINT_ORIGIN__\/terms-of-service\//);
  assert.doesNotMatch(privacy, /manaviitp123@gmail\.com/i);
  assert.doesNotMatch(authScreen, /thinkwithsujeet\.in/i);
  assert.doesNotMatch(adminAuthScreen, /QRtoPrint/);
  assert.match(authScreen, /href="\/terms-of-service\/"/);
  assert.match(authScreen, /href="\/privacy-policy\/"/);
  assert.match(authScreen, /auth\.forgotPassword/);
  assert.match(landing, /href="\/terms-of-service\/"/);
});
