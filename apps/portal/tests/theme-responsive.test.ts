import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { readDarkModePreference } from "../src/ui-preferences.ts";
import {
  LEGACY_THEME_PREFERENCE_KEY,
  THEME_PREFERENCE_KEY,
  THEME_UPDATED_AT_KEY,
  nextThemePreferenceTimestamp,
  readThemePreference,
  resolveThemePreference,
  writeThemePreference,
  type ThemePreferenceStorage,
} from "../src/theme-preference.ts";
import { getLocalPreviewEndpointCandidates, isPrivateLocalPreviewEndpoint } from "../src/local-preview-routing.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");


test("folder and per-file Copies inputs capture values before scheduling React state updates", () => {
  const app = read("../src/App.tsx");
  const copyLabels: string[] = [];
  let cursor = 0;
  while (true) {
    const start = app.indexOf('<label className="customer-folder-copies">', cursor);
    if (start < 0) break;
    const end = app.indexOf("</label>", start);
    assert.ok(end > start, "Each Copies label must be properly closed.");
    copyLabels.push(app.slice(start, end));
    cursor = end + "</label>".length;
  }
  assert.equal(copyLabels.length, 2, "The shared flow must have folder-default and per-file Copies inputs.");

  for (const [index, copyLabel] of copyLabels.entries()) {
    const setter = index === 0 ? "setGroupSettings(current=>" : "setFileSettings(current=>";
    const blurStart = copyLabel.indexOf("onBlur={event=>{");
    assert.ok(blurStart >= 0, "Each Copies input must keep a blur handler.");
    const changeHandler = copyLabel.slice(copyLabel.indexOf("onChange={event=>{"), blurStart);
    const blurHandler = copyLabel.slice(blurStart);

    for (const [name, handler] of [["change", changeHandler], ["blur", blurHandler]] as const) {
      const captureIndex = handler.indexOf("event.currentTarget.value");
      const updateIndex = handler.indexOf(setter);
      assert.ok(captureIndex >= 0 && updateIndex > captureIndex,
        `The ${name} handler must read currentTarget before scheduling the state update.`);
      assert.equal(handler.indexOf("event.currentTarget", updateIndex), -1,
        `The ${name} handler must not read currentTarget inside a state updater.`);
    }
  }
});

test("platform operational checkbox captures its event value before scheduling state", () => {
  const source = read("../src/PlatformOperationsSection.tsx");
  assert.ok(source.includes("const checked = event.target.checked;"));
  assert.ok(source.includes("allowPaidJobClaimsWhenSuspended: checked"));
  assert.ok(!source.includes("allowPaidJobClaimsWhenSuspended: event.target.checked"));
});

test("first web visit is light and existing QRtoPrint theme choices migrate to SmartPrint", () => {
  const html = read("../index.html");
  const desktopHtml = read("../../desktop/index.html");
  assert.equal(readDarkModePreference(), false);
  for (const source of [html, desktopHtml]) {
    assert.match(source, /localStorage\.getItem\("smartprint\.theme"\)/);
    assert.match(source, /localStorage\.getItem\("qrtoprint\.theme"\)/);
    assert.match(source, /smartprint\.theme\.updatedAt/);
    assert.match(source, /document\.documentElement\.dataset\.theme = theme/);
  }
});

test("legacy Light and Dark preferences migrate without losing the selected theme", () => {
  class MemoryStorage implements ThemePreferenceStorage {
    values = new Map<string, string>();
    getItem(key: string) { return this.values.get(key) ?? null; }
    setItem(key: string, value: string) { this.values.set(key, value); }
    removeItem(key: string) { this.values.delete(key); }
  }

  for (const theme of ["light", "dark"] as const) {
    const storage = new MemoryStorage();
    storage.setItem(LEGACY_THEME_PREFERENCE_KEY, theme);
    const migrated = readThemePreference(storage);
    assert.equal(migrated.theme, theme);
    assert.equal(storage.getItem(THEME_PREFERENCE_KEY), theme);
    assert.equal(storage.getItem(LEGACY_THEME_PREFERENCE_KEY), null);
  }
});

test("canonical SmartPrint preference wins over the legacy alias", () => {
  class MemoryStorage implements ThemePreferenceStorage {
    values = new Map<string, string>();
    getItem(key: string) { return this.values.get(key) ?? null; }
    setItem(key: string, value: string) { this.values.set(key, value); }
    removeItem(key: string) { this.values.delete(key); }
  }
  const storage = new MemoryStorage();
  storage.setItem(THEME_PREFERENCE_KEY, "light");
  storage.setItem(LEGACY_THEME_PREFERENCE_KEY, "dark");
  assert.equal(readThemePreference(storage).theme, "light");
  assert.equal(storage.getItem(LEGACY_THEME_PREFERENCE_KEY), null);
});

test("native and embedded preferences reconcile by newest change and explicit native choice", () => {
  assert.equal(resolveThemePreference(
    { theme: "dark", updatedAt: 20 },
    { theme: "light", updatedAt: 10, explicit: true },
  ), "dark");
  assert.equal(resolveThemePreference(
    { theme: "dark", updatedAt: 10 },
    { theme: "light", updatedAt: 20, explicit: false },
  ), "light");
  assert.equal(resolveThemePreference(
    { theme: "dark", updatedAt: 0 },
    { theme: "light", updatedAt: 0, explicit: true },
  ), "light");
  assert.equal(resolveThemePreference(
    { theme: "dark", updatedAt: 0 },
    { theme: "light", updatedAt: 0, explicit: false },
  ), "dark");
});

test("theme preference writes canonical key and advances timestamps monotonically", () => {
  class MemoryStorage implements ThemePreferenceStorage {
    values = new Map<string, string>();
    getItem(key: string) { return this.values.get(key) ?? null; }
    setItem(key: string, value: string) { this.values.set(key, value); }
    removeItem(key: string) { this.values.delete(key); }
  }
  const storage = new MemoryStorage();
  const updatedAt = nextThemePreferenceTimestamp(100, 100, 120);
  assert.equal(updatedAt, 121);
  assert.equal(writeThemePreference(storage, "dark", updatedAt), true);
  assert.equal(storage.getItem(THEME_PREFERENCE_KEY), "dark");
  assert.equal(storage.getItem(THEME_UPDATED_AT_KEY), "121");
});

test("one accessible theme control is available to all application route families", () => {
  const toggle = read("../src/ThemeToggleButton.tsx");
  const app = read("../src/App.tsx");
  const publicPage = read("../src/PublicLandingPage.tsx");
  const shopAuth = read("../src/AuthScreen.tsx");
  const adminAuth = read("../src/PlatformAdminAuthScreen.tsx");
  const admin = read("../src/PlatformAdminConsole.tsx");

  assert.match(toggle, /useLocale/);
  assert.match(toggle, /translateUiText\(locale, dark \? "Switch to light theme" : "Switch to dark theme"\)/);
  assert.match(toggle, /aria-label=\{label\}/);
  assert.match(toggle, /title=\{label\}/);
  assert.match(app, /<PublicLandingPage dark=\{dark\} onToggleTheme=\{toggleTheme\}/);
  assert.match(app, /<CustomerEntry publicCode=\{route\.publicCode\} dark=\{dark\}/);
  assert.match(app, /<ShopConsole tokens=\{tokens\} onSignOut=\{onShopSignOut\} dark=\{dark\}/);
  assert.match(app, /<PlatformAdminConsole tokens=\{tokens\} onSignOut=\{onAdminSignOut\} dark=\{dark\}/);
  assert.match(publicPage, /ThemeToggleButton/);
  assert.match(shopAuth, /ThemeToggleButton/);
  assert.match(adminAuth, /ThemeToggleButton/);
  assert.match(admin, /ThemeToggleButton/);
});

test("light and dark palettes cover authentication, customer QR and public landing surfaces", () => {
  const css = read("../src/styles.css");
  const landing = read("../src/public-landing.css");

  assert.match(css, /html\[data-theme="light"\] \.auth-screen/);
  assert.match(css, /html\[data-theme="dark"\] \.customer-entry/);
  assert.match(css, /\.theme-toggle-button/);
  assert.match(landing, /html\[data-theme="dark"\] \.sp-public/);
  assert.match(css, /html\[data-theme="dark"\] \.customer-entry:not\(\.smartprint-native\) \.entry-local-agent\s*\{[^}]*background:\s*#182335[^}]*border-color:\s*#344158/s,
    "The browser customer local-agent card must switch to a dark surface with readable copy.");
  assert.match(landing, /html\[data-theme="dark"\] \.sp-public \.sp-download-card h3\s*\{[^}]*color:\s*#edf1fa/s,
    "Download card titles must not retain dark foregrounds on dark card surfaces.");
  assert.match(css, /html\[data-theme="dark"\] \.auth-input input::placeholder\s*\{[^}]*color:\s*#aab6ca/s,
    "Dark authentication placeholders must remain readable on dark input surfaces.");
  assert.match(css, /html\[data-theme="dark"\] \.auth-card-footer,[\s\S]*?color:\s*#aab6ca/s,
    "Dark authentication helper text must not use the legacy low-contrast footer colour.");
  const photoStudio = read("../src/PhotoStudio.module.css");
  const photoStudioComponent = read("../src/PhotoStudio.tsx");
  assert.match(photoStudio, /\.panelHeadingRow\s*\{[^}]*display:flex[^}]*\}/s,
    "Photo Studio title and help control must remain aligned in a dedicated header row.");
  assert.match(photoStudio, /\.helpTooltipPanel\s*\{[^}]*display:grid[^}]*line-height:1\.65/s,
    "Photo Studio guidance must use readable line spacing in its contextual panel.");
  assert.match(photoStudioComponent, /aria-label=\{t\("Help: \{panel\}",\{panel:panelTitle\}\)\}/);
  assert.match(photoStudioComponent, /role="region" aria-label=\{t\("\{panel\} guidance",\{panel:panelTitle\}\)\}/,
    "Photo Studio helper content must be available in the accessible contextual-help region.");
});

test("web shell keeps navigation, header and workspace independently usable at desktop and mobile sizes", () => {
  const css = read("../src/styles.css");
  assert.match(css, /@media \(min-width: 851px\)/);
  assert.match(css, /@media \(max-width: 850px\)/);
  assert.match(css, /\.app-shell > \.sidebar > \.primary-nav\s*\{[^}]*overflow-y:\s*auto/s);
  assert.match(css, /\.app-shell > \.main-panel > \.topbar\s*\{[^}]*position:\s*sticky/s);
  assert.match(css, /\.app-shell > \.main-panel > \.content-wrap\s*\{[^}]*overflow-y:\s*auto/s);
  assert.match(css, /html, body\s*\{[^}]*min-width:\s*320px/s);
});

test("theme-color metadata exists before the first-paint preference script", () => {
  for (const path of ["../index.html", "../photo-studio-offline.html", "../../desktop/index.html"]) {
    const source = read(path);
    const meta = source.indexOf('<meta name="theme-color"');
    const script = source.indexOf("<script>");
    assert.ok(meta >= 0 && script > meta, `${path} must declare theme-color before applying the saved appearance.`);
    assert.match(source, /color\.content = theme === "dark" \? "#0c0f16" : "#f4f6fa"/);
  }
});

test("workspace secondary text palettes meet WCAG AA for normal-size labels", () => {
  const css = read("../src/styles.css");
  const color = (hex: string) => {
    const value = hex.replace("#", "");
    return [0, 2, 4].map(offset => parseInt(value.slice(offset, offset + 2), 16) / 255)
      .map(channel => channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4);
  };
  const contrast = (foreground: string, background: string) => {
    const f = color(foreground), b = color(background);
    const luminance = (channels: number[]) => channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722;
    const [high, low] = [luminance(f), luminance(b)].sort((a, b) => b - a);
    return (high + 0.05) / (low + 0.05);
  };
  assert.match(css, /html\[data-theme="dark"\] \.app-shell:not\(\.light\)\s*\{[^}]*--faint:\s*#8996aa/s);
  assert.match(css, /\.app-shell\.light\s*\{[^}]*--faint:\s*#626f84/s);
  assert.ok(contrast("#8996aa", "#141a25") >= 4.5, "Dark secondary labels need 4.5:1 contrast.");
  assert.ok(contrast("#626f84", "#f4f6fa") >= 4.5, "Light secondary labels need 4.5:1 contrast.");
});

test("workspace styles retain one authoritative appearance palette", () => {
  const css = read("../src/styles.css");
  const desktop = read("../../desktop/src/desktop.css");
  assert.ok(!css.includes("--accent:#ff9a52"));
  assert.ok(!css.includes("--accent:#e96f23"));
  assert.ok(css.includes(".app-shell.light{color-scheme:light;--bg:#f4f6fa"));
  assert.ok(desktop.includes("--muted: #5f6b80;"));
  assert.ok(desktop.includes("--faint: #626f84;"));
  assert.ok(desktop.includes("--muted: #aab6ca;"));
  assert.ok(desktop.includes("--faint: #8996aa;"));
});


test("QR station preview and print surface use the same canonical poster artwork", () => {
  const app = read("../src/App.tsx");
  const poster = read("../src/QrStationPrintDocument.tsx");
  const exporter = read("../src/qr-station-export.ts");
  const css = read("../src/styles.css");

  assert.match(app, /function QrStationArtworkPreview/);
  assert.match(app, /buildQrStationArtworkSvg\(\{/);
  assert.match(app, /<QrStationArtworkPreview station=\{station\} profile=\{profile\}\/>/);
  assert.match(app, /querySelector<SVGSVGElement>\("\.qr-code-frame svg"\)/);
  assert.match(app, /station-poster-preview/);
  assert.match(app, /<QrStationPrintDocument artwork=\{printingArtwork/);
  assert.match(poster, /createPortal\([\s\S]*document\.body/);
  assert.match(poster, /buildQrStationArtworkSvg\(artwork\.options, artwork\.qrSvgMarkup\)/);
  assert.match(poster, /className="qr-print-poster"/);
  assert.equal((app.match(/<QRCode value=\{station\.publicUrl\?\?""\}/g) ?? []).length, 1,
    "The on-screen preview owns the one QR SVG source used by all poster actions.");
  assert.match(exporter, /width="2480" height="1748" viewBox="0 0 2100 1480"/);
  assert.match(exporter, /Scan this QR code/);
  assert.match(exporter, /SCAN TO PRINT/);
  assert.match(css, /@page\s*\{\s*size:\s*A5 landscape;\s*margin:\s*0;/);
  assert.match(css, /body > #root, body > #smartprint-desktop-root\s*\{\s*display:\s*none\s*!important;/);
  assert.match(css, /body > \.qr-print-document\s*\{[^}]*width:\s*210mm[^}]*height:\s*148mm/s);
  assert.match(css, /\.qr-print-document img\.qr-print-poster\s*\{[^}]*width:\s*210mm[^}]*height:\s*148mm/s);
  assert.match(css, /\.station-poster-preview\s*\{[^}]*width:\s*100%[^}]*object-fit:\s*contain/s);
});

test("QR poster instructions clearly explain the customer journey from scanning to collection", () => {
  const exporter = read("../src/qr-station-export.ts");
  const css = read("../src/styles.css");

  assert.match(exporter, /YOUR PRINTING, MADE SIMPLE/);
  assert.match(exporter, /Scan this QR code/);
  assert.match(exporter, /Open the link, then choose or photograph your documents\./);
  assert.match(exporter, /Send for shop review/);
  assert.match(exporter, /Your shop checks the files before printing\./);
  assert.match(exporter, /Collect your printouts/);
  assert.match(exporter, /Visit the counter when your copies are ready\./);
  assert.match(exporter, /START HERE/);
  assert.match(exporter, /SCAN TO PRINT/);
  assert.match(css, /\.station-poster-preview-loading/);
  assert.match(css, /\.qr-poster-action-buttons\s*\{[^}]*grid-template-columns:\s*repeat\(3,minmax\(0,1fr\)\)/s);
  assert.match(css, /\.qr-poster-action-buttons button\s*\{[^}]*min-height:\s*44px/s);
  assert.match(css, /\.qr-poster-action-buttons button:last-child\s*\{\s*grid-column:\s*1\/-1/s);
});

test("batch routing enforces local-computer ownership and preserves print-time audit identity", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const css = read("../src/styles.css");

  assert.match(app, /Assign one printer for all files in batch/);
  assert.match(app, /One printer is used for all active files/);
  assert.match(app, /pages requested/);
  assert.match(app, /Save as PDF/);
  assert.match(app, /Saves a PDF, not paper/);
  assert.match(app, /requiredLocalAgentId/);
  assert.match(app, /localComputerIdentityConflict/);
  assert.match(app, /lockedPrinterOnWrongComputer/);
  assert.match(app, /Shop computer:/);
  assert.match(app, /Paper output manually confirmed by/);
  assert.match(app, /Cloud-assisted upload is now selected/);
  assert.match(app, /Your original print request is saved/);
  assert.match(app, /will not create a duplicate print job/);
  assert.doesNotMatch(app, /resume that same upload without creating another print job/);
  assert.match(api, /local-upload-tickets.*cloud-recovery/);
  assert.doesNotMatch(app, /aria-label=\{"Assign printer for "\+job\.jobNumber\}/);
  assert.match(api, /printerAgentName\?: string \| null/);
  assert.match(api, /outputConfirmedByName\?: string \| null/);
  assert.match(api, /documentAgentDeviceId\?: string \| null/);
  assert.match(css, /\.queue-batch-file-printer/);
  assert.match(css, /\.printer-duplicate-warning/);
  assert.match(css, /\.queue-batch-assignment-note\{font-size:12px/);
});

test("customer upload form clearly supports backend-approved image formats", () => {
  const app = read("../src/App.tsx");
  const customerFlowStart = app.indexOf("function CustomerPrintFlow(");
  const customerFlowEnd = app.indexOf("function UploadIcon()", customerFlowStart);
  assert.ok(customerFlowStart >= 0 && customerFlowEnd > customerFlowStart,
    "The shared customer upload form must remain present.");
  const customerFlow = app.slice(customerFlowStart, customerFlowEnd);
  assert.ok(customerFlow.includes("Add documents or images"));
  assert.ok(customerFlow.includes("Select documents or images"));
  assert.ok(customerFlow.includes("PDF, JPG or PNG"));
  assert.ok(app.includes('const contentType=await identifySupportedDocument(candidate);'),
    "Customer file selection must inspect document bytes, not trust filename extensions or browser MIME labels.");
  assert.ok(app.includes("contentType!==null"), "Only supported content signatures may enter the customer print flow.");
  assert.doesNotMatch(customerFlow,/accept="[^"]*(?:\.pdf|application\/pdf|image\/jpeg|image\/png)/,
    "The browser picker must not hide valid documents based on potentially incorrect extension or MIME labels.");
  assert.ok(app.includes("identifySupportedDocument(candidate)"), "The shared selection handler must classify every candidate by content.");
});

test("Android customer printing uses the same single Copies control and event handlers as the browser", () => {
  const app = read("../src/App.tsx");
  const customerFlowStart = app.indexOf("function CustomerPrintFlow(");
  const customerFlowEnd = app.indexOf("function UploadIcon()", customerFlowStart);
  assert.ok(customerFlowStart >= 0 && customerFlowEnd > customerFlowStart,
    "The shared CustomerPrintFlow component must remain present.");
  const customerFlow = app.slice(customerFlowStart, customerFlowEnd);
  assert.ok(app.includes("<CustomerPrintFlow dark={dark} publicCode={publicCode}"), "Customer print flow follows the saved appearance.");
  assert.ok(customerFlow.includes('navigator.userAgent.includes("SmartPrintAndroid/1")'));
  assert.equal((customerFlow.match(/customer-folder-copies/g) ?? []).length, 2,
    "There must be one folder-default Copies input and one per-file Custom override in the shared flow.");
  assert.ok(customerFlow.includes("onChange={event=>{"));
  assert.ok(customerFlow.includes("onBlur={event=>{"));
  const copiesStart = customerFlow.indexOf('<label className="customer-folder-copies">');
  const copiesEnd = customerFlow.indexOf("</label>", copiesStart);
  const copiesInput = customerFlow.slice(copiesStart, copiesEnd);
  assert.doesNotMatch(copiesInput, /nativeAppMode/,
    "Android mode may change presentation, but must not fork Copies behaviour.");
});

test("shop connection guidance keeps hotspot setup clear for owners", () => {
  const app = read("../src/App.tsx");
  assert.match(app, /Choose the Wi-Fi or hotspot customers will use to send documents/);
  assert.match(app, /Shop Wi-Fi or hotspot/);
  assert.match(app, /Check with another phone/);
  assert.match(app, /Connect another phone to this same Wi-Fi or hotspot/);
  assert.match(app, /phone sharing the hotspot cannot join it/);
  assert.match(app, /This screen updates automatically when the phone connects/);
  assert.match(app, /Check that the second phone is on the selected Wi-Fi or hotspot/);
  assert.match(app, /Some hotspots block devices from communicating; try shop Wi-Fi instead/);
  assert.match(app, /Connect this computer to the shop Wi-Fi or hotspot, then refresh/);
  assert.doesNotMatch(app, /Connect this computer to the Wi-Fi or network you use at the shop/);
});

test("customer local-upload recovery explains shop Wi-Fi and hotspot without adding setup steps", () => {
  const app = read("../src/App.tsx");
  assert.match(app, /same Wi-Fi or hotspot as the shop computer/);
  assert.match(app, /same shop Wi-Fi or hotspot/);
  assert.match(app, /The shop computer isn't reachable on this Wi-Fi\. Choose Secure queue · HTTPS to continue/);
  assert.match(app, /Shop connection ready/);
});


test("shop owner navigation groups daily work and moves account destinations into the header menu", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");
  const sidebarStart = app.indexOf('<aside className={sidebarOpen');
  const sidebarEnd = app.indexOf("</aside>", sidebarStart);
  assert.ok(sidebarStart >= 0 && sidebarEnd > sidebarStart, "The shop navigation sidebar must remain present.");
  const sidebar = app.slice(sidebarStart, sidebarEnd);

  assert.match(app, /const sectionGroups:/);
  assert.match(sidebar, /sectionGroups\.map/);
  assert.doesNotMatch(sidebar, /plan-card|support-link|profile-row/,
    "Trial, help and owner controls must not be permanently pinned in the sidebar.");
  assert.match(app, /t\("Personal details"\)/);
  assert.match(app, /t\("Shop profile & branding"\)/);
  assert.match(app, /t\("Trial & subscription"\)/);
  assert.match(app, /t\("Help & support"\)/);
  assert.match(app, /t\("Sign out"\)/);
  assert.match(app, /accountMenuOpen/);
  assert.ok(app.indexOf("const [accountMenuOpen") < app.indexOf("if (!accountMenuOpen) return"),
    "The account-menu state must be initialized before its dismissal effect reads it.");
  assert.match(app, /HelpSupportModal/);
  assert.match(css, /\.app-shell \.nav-group-items\s*\{/);
});

test("shop workspace content expands into the space left after the sidebar", () => {
  const css = read("../src/styles.css");
  const app = read("../src/App.tsx");

  assert.match(css, /\.app-shell > \.main-panel\s*\{[^}]*flex:\s*1 1 0%/s);
  assert.match(css, /\.app-shell > \.main-panel > \.content-wrap\s*\{[^}]*width:\s*100%[^}]*max-width:\s*1920px/s);
  assert.match(css, /\.app-shell \.customers-search\s*\{[^}]*max-width:\s*none/s);
  assert.match(app, /activePageTitle/);
  assert.match(css, /@media \(max-width: 850px\)/);
  assert.match(css, /@media \(max-width: 600px\)/);
});


test("shop owner personal details are editable from the account menu without mixing shop branding", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const settingsStart = app.indexOf("function SettingsPage");
  const settingsEnd = app.indexOf("function ShopOwnerAccountModal", settingsStart);
  const settings = app.slice(settingsStart, settingsEnd);
  const modalStart = app.indexOf("function ShopOwnerAccountModal");
  const modalEnd = app.indexOf("function HelpSupportModal", modalStart);
  const modal = app.slice(modalStart, modalEnd);

  assert.match(app, /Personal details/);
  assert.match(app, /ownerAccountOpen/);
  assert.match(app, /ShopOwnerAccountModal/);
  assert.match(api, /updateShopOwnerAccount/);
  assert.match(api, /ownerEmail: string/);
  assert.match(modal, /Your name/);
  assert.match(modal, /Sign-in email/);
  assert.match(modal, /Current password/);
  assert.match(modal, /emailChanged/);
  assert.doesNotMatch(modal, /useEffect\(/,
    "The modal must not reset typed email state in a post-mount effect.");
  assert.doesNotMatch(settings, /ownerEmail|Current password/,
    "Personal sign-in details must stay separate from customer-facing shop branding.");
});


test("native customer UI follows explicit SmartPrint theme and marks selected upload mode", () => {
  const css = read("../src/styles.css");
  const app = read("../src/App.tsx");
  assert.doesNotMatch(css, /@media\s*\(prefers-color-scheme:\s*dark\)/,
    "The OS dark preference must not override a saved SmartPrint light theme.");
  assert.match(css, /html\[data-theme="dark"\] \.customer-entry\.smartprint-native/);
  assert.match(css, /\.customer-entry\.smartprint-native \.customer-upload-mode\.selected/);
  assert.match(css, /customer-upload-mode\.selected::after[\s\S]*?Selected/);
  assert.match(app, /aria-pressed=\{uploadMode==="LOCAL"\}/);
  assert.match(app, /aria-pressed=\{uploadMode==="CLOUD"\}/);
});


test("customer N-up choices come only from the assigned printer driver while other settings remain independent", () => {
  const app = read("../src/App.tsx");
  const flowStart = app.indexOf("function CustomerPrintFlow(");
  const flowEnd = app.indexOf("function UploadIcon()", flowStart);
  assert.ok(flowStart >= 0 && flowEnd > flowStart,
    "The shared customer print flow must remain present.");
  const flow = app.slice(flowStart, flowEnd);

  assert.ok(flow.includes("Private Printing is available only with a live paired Agent/key and a ready"));
  assert.ok(flow.includes("const privateQueueReady = localAgent?.printerStatus === \"Ready\""));
  assert.ok(flow.includes("const supportedPagesPerSheet=hasAssignedPrinter"));
  assert.ok(flow.includes("parseCustomerPagesPerSheetCapabilities(printerCapabilitiesJson)"));
  assert.ok(flow.includes("const pagesPerSheetDirection=hasAssignedPrinter"));
  assert.ok(flow.includes("const nupOptions=pagesPerSheetDirection"));
  assert.ok(flow.includes("nupOptions.includes(selected.pagesPerSheet??1)"));
  assert.doesNotMatch(flow, /disabled=\{!supportsColour\}|disabled=\{!supportsDuplex\}|a4NotConfirmed/);
  // The output-density choice is opt-in and available only for reported PDF options.
  assert.ok(flow.includes("pagesPerSheet:selected.advancedEnabled&&isCustomerPdf(candidate)"));
  assert.ok(flow.includes("pagesPerSheet:1"));
  // ID Studio keeps A4 portrait, one copy and single-sided output.
  assert.ok(flow.includes("if(isSmartPrintIdDocument(candidate)) {"));
  assert.ok(flow.includes("copies:1,colourMode:defaults.colourMode,isDuplex:false,paperSize:\"A4\",orientation:\"PORTRAIT\",pagesPerSheet:1"));
});

test("folder defaults inherit to files and advanced paper options are opt-in", () => {
  const app = read("../src/App.tsx");
  const flowStart = app.indexOf("function CustomerPrintFlow(");
  const flowEnd = app.indexOf("function UploadIcon()", flowStart);
  const flow = app.slice(flowStart, flowEnd);

  assert.ok(flow.includes("advancedEnabled:false"));
  assert.ok(flow.includes("const selected=own?.custom?{...defaults,...own}:defaults;"));
  assert.ok(flow.includes("checked={defaults.advancedEnabled}"));
  assert.ok(flow.includes("checked={own.advancedEnabled}"));
  assert.ok(flow.includes("{!isIdStudioGroup&&defaults.advancedEnabled&&"));
  assert.ok(flow.includes("<span>{t(\"ID sheet\")}</span>"));
  assert.ok(flow.includes("<span>{t(\"Print mode\")}</span>"));
  assert.ok(flow.includes('>{t("B&W")}</button>'));
  assert.ok(flow.includes('>{t("Colour")}</button>'));
  assert.ok(flow.includes("A4\",orientation:\"PORTRAIT\""));
  assert.ok(flow.includes('{defaults.colourMode==="Mono"'));
  assert.ok(flow.includes('Copies · all files'));
});

test("offline requests use the existing secure queue and owner changes require customer approval", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const server = read("../../../src/SmartPrint.Api/Program.cs");

  assert.ok(app.includes("secureQueueFallbackEnabled"));
  assert.ok(server.includes('publicApi.MapPost("/sessions/current/local-upload-tickets/{ticketId:guid}/cloud-recovery"'));
  assert.ok(server.includes("if (!subscription.CloudAssistedPrintingEnabled && recoveryAgentAvailable)"));
  assert.doesNotMatch(api, /X-Print-Queue-Fallback|allowQueueFallback/);
  assert.doesNotMatch(server, /X-Print-Queue-Fallback|queueFallbackRequested/);
  assert.ok(server.includes('shop.MapPatch("/print-jobs/{jobId:guid}/settings"'));
  assert.ok(server.includes('job.Status = "AWAITING_CUSTOMER_APPROVAL";'));
  assert.ok(app.includes("onUpdateSettings={updatePrintJobSettings}"));
});

test("customer paper summaries reflect advanced folder and per-file choices", () => {
  const app = read("../src/App.tsx");
  assert.match(app, /customer-paper-default">\{defaults\.advancedEnabled\?defaults\.paperSize:"A4"\}/);
  assert.match(app, /customer-paper-default">\{own\.advancedEnabled\?own\.paperSize:"A4"\}/);
  assert.match(app, /entry\.quote!\.paperSize/);
  assert.match(app, /item\.job\.paperSize\?\?"A4"/);
});

test("all print settings controls capture React event values before state updaters", () => {
  const app = read("../src/App.tsx");
  const setters = ["setGroupSettings(current=>","setFileSettings(current=>","setEditingPrintSettings(current=>"];
  for (const setter of setters) {
    const lines = app.split("\n").filter(line => line.includes(setter));
    assert.ok(lines.length > 0, `${setter} must remain part of the shared print settings flow.`);
    assert.ok(lines.every(line => !line.includes("event.currentTarget") && !line.includes("event.target")),
      `${setter} must use values captured before entering the state updater.`);
  }
  assert.match(app, /const advancedEnabled=event\.currentTarget\.checked/);
  assert.match(app, /const paperSize=event\.currentTarget\.value/);
  assert.match(app, /const orientation=event\.currentTarget\.value/);
  assert.match(app, /const copies=Math\.max\(1,Math\.min\(100,Number\(event\.currentTarget\.value\)\|\|1\)\)/);
});


test("PDF footer branding is opt-in per batch and cannot cover source content or paper output", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const server = read("../../../src/SmartPrint.Api/Program.cs");
  const contracts = read("../../../src/SmartPrint.Api/Contracts/ApiContracts.cs");
  const agent = read("../../../src/SmartPrint.Agent/WindowsPrintExecutor.cs");
  const pdfOverlay = read("../../../src/SmartPrint.Agent/PdfBrandingOverlay.cs");
  const queueModels = read("../../../src/SmartPrint.Agent/AgentQueueModels.cs");
  const safetyRules = read("../../../src/SmartPrint.Agent/PdfBrandingRules.cs");

  assert.ok(app.includes('useState(()=>!hasIdDocument&&jobs.some(job=>job.pdfBrandingEnabled===true))'));
  assert.ok(app.includes('checked={pdfBrandingEnabled&&!hasIdDocument} disabled={busy||hasIdDocument}'));
  assert.ok(api.includes('body: JSON.stringify({ reviewedJobIds, acceptedJobIds, pdfBrandingEnabled })'));
  assert.ok(contracts.includes('bool PdfBrandingEnabled = false'));
  assert.ok(server.includes('request.PdfBrandingEnabled'));
  assert.ok(server.includes('job.PdfBrandingEnabled = request.PdfBrandingEnabled'));
  assert.match(server, /foreach \(var job in lockedJobs\)\s*\{\s*if \(job\.PdfBrandingEnabled/);
  assert.doesNotMatch(server, /foreach \(var job in allBatchJobs\)\s*\{\s*if \(job\.PdfBrandingEnabled/);
  assert.ok(server.includes('candidate.PdfBrandingEnabled'));
  assert.ok(queueModels.includes('bool PdfBrandingEnabled = false'));
  assert.ok(agent.includes('"SMARTPRINT_BRANDED_PDF_RENDERER"'));
  assert.ok(agent.includes('PdfBrandingOverlay.TryCreate(entry, bytes, pdfRaster.HasDigitalSignatures, pdfRaster.HasInteractiveForms, cancellationToken)'));
  assert.ok(agent.includes('Never raster-paint a fallback PDF'));
  assert.ok(!agent.includes('ApplySmartPrintFooter(page'));
  assert.ok(pdfOverlay.includes('PdfBrandingRules.HasSafeFooterBand(packed, width, height, bandHeight)'));
  assert.ok(safetyRules.includes('RequiredBlankBandPoints = 20f'));
  assert.ok(server.includes('item.PdfBrandingEnabled'));
  assert.ok(app.includes('jobStatus.pdfBrandingEnabled&&<div className="customer-branding-note">'));
  assert.ok(app.includes('Footer only appears on PDFs with a verified blank bottom margin.'));
  assert.ok(app.includes('Digitally signed or interactive PDFs remain unchanged.'));
});


test("contextual information stays concise and is accessible by hover, focus and tap", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");
  assert.match(app, /function InfoTooltip/);
  assert.match(app, /aria-describedby=\{tooltipId\}/);
  assert.match(app, /const tooltipRef=useRef<HTMLSpanElement>\(null\)/);
  assert.match(app, /getBoundingClientRect\(\)/);
  assert.match(app, /const left=Math\.max\(gutter,Math\.min\(anchor\.left,maxLeft\)\)/);
  assert.match(app, /onMouseEnter=\{openTooltip\}/);
  assert.match(app, /onClick=\{openTooltip\}/);
  assert.match(app, /Files stay on this computer\. Reconnect it to use its printers\./);
  assert.match(app, /To switch computers, upload a new Cloud-assisted batch\./);
  assert.match(app, /jobStatus\.pdfBrandingEnabled&&<div className="customer-branding-note">/);
  assert.doesNotMatch(app, /If this request is saved as a PDF, a small SmartPrint by QuantaEdge footer/);
  assert.match(css, /\.context-info-tooltip\s*\{[^}]*position:\s*fixed/s);
  assert.match(css, /\.context-info:focus-within \.context-info-tooltip/);
  assert.match(css, /\.context-info\.context-info-open \.context-info-tooltip/);
});

test("customer payment settings refresh without reopening the QR session and explain disabled cash", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const server = read("../../../src/SmartPrint.Api/Program.cs");
  assert.match(app, /paymentOptions:session\.paymentOptions/);
  assert.match(app, /Cash at counter unavailable/);
  assert.match(app, /Disabled · customers will not see cash at the counter\./);
  assert.match(api, /paymentOptions: \{ upiEnabled: boolean; upiId\?: string \| null; payeeName\?: string \| null; cashEnabled: boolean; instantPaymentEnabled: boolean \}/);
  assert.match(server, /var paymentOptions = await db\.ShopPaymentProfiles\.AsNoTracking\(\)/);
  assert.match(server, /PaymentOptions = paymentOptions/);
  assert.match(server, /CashEnabled = false/);
});

test("Windows local document previews prefer the paired Agent loopback endpoint", () => {
  const api = read("../src/api.ts");
  const routing = read("../src/local-preview-routing.ts");
  const desktop = read("../../desktop/src-tauri/tauri.conf.json");
  assert.ok(routing.includes("function isPrivateLocalPreviewEndpoint(value: string, allowLoopback = false)"));
  assert.ok(routing.includes('loopbackIpv4 = endpoint.hostname === "127.0.0.1"'));
  assert.ok(routing.includes('LOCAL_AGENT_PREVIEW_ENDPOINT = "http://127.0.0.1:17842"'));
  assert.ok(api.includes("getLocalPreviewEndpointCandidates(isDesktopApp(), source.endpoints)"));
  assert.ok(api.includes("isPrivateLocalPreviewEndpoint(value, isDesktopApp())"));
  assert.ok(desktop.includes("http://127.0.0.1:17842"));
  assert.ok(api.includes("The paired shop computer did not respond. Check that the Windows Print Agent is running and connected"));
  assert.ok(api.includes("Could not connect to the paired shop computer. Check that the Windows Print Agent is running and allowed through Windows Firewall"));
});

test("customer uploader is centred and shared light-theme text tokens meet readable contrast", () => {
  const css = read("../src/styles.css");
  const uploaderThemeGuard = css.slice(css.indexOf("Theme foreground and surface must change together"));
  assert.ok(uploaderThemeGuard.includes(".customer-entry:not(.smartprint-native) .customer-upload-zone {"));
  assert.ok(uploaderThemeGuard.includes("transition: border-color .18s;"));
  const desktop = read("../../desktop/src/desktop.css");
  assert.match(css, /customer-entry-card--upload \.customer-print-flow\{width:min\(100%,1040px\);margin-inline:auto\}/);
  assert.match(css, /customer-flow-heading\{align-items:center;justify-content:center;flex-direction:column/);
  assert.match(css, /customer-upload-picker-grid\{width:min\(100%,860px\);margin-inline:auto\}/);
  assert.match(css, /--faint:#5f6b80/);
  assert.match(css, /--muted:#59677e/);
  assert.match(desktop, /--faint: #5f6b80;/);
  assert.match(desktop, /--muted: #59677e;/);
});


test("native Windows preview tries loopback first and retains advertised LAN fallback", () => {
  const advertised = ["http://192.168.1.20:17842/", "http://10.0.0.8:17842/"];
  assert.deepEqual(getLocalPreviewEndpointCandidates(true, advertised), ["http://127.0.0.1:17842", ...advertised]);
  assert.equal(isPrivateLocalPreviewEndpoint("http://127.0.0.1:17842", true)?.origin, "http://127.0.0.1:17842");
});

test("browser preview cannot add or target loopback, and public endpoints are rejected", () => {
  const advertised = ["http://192.168.1.20:17842/"];
  assert.deepEqual(getLocalPreviewEndpointCandidates(false, advertised), advertised);
  assert.equal(isPrivateLocalPreviewEndpoint("http://127.0.0.1:17842", false), null);
  assert.equal(isPrivateLocalPreviewEndpoint("http://8.8.8.8:17842/"), null);
  assert.equal(isPrivateLocalPreviewEndpoint("http://localhost:17842/"), null);
  assert.equal(isPrivateLocalPreviewEndpoint("https://192.168.1.20:17842/"), null);
  assert.equal(isPrivateLocalPreviewEndpoint("http://192.168.1.20:17842/extra"), null);
  assert.equal(isPrivateLocalPreviewEndpoint("http://user@192.168.1.20:17842/"), null);
});

test("local preview endpoint candidates are deduplicated and bounded", () => {
  const advertised = Array.from({length: 10}, (_, index) => `http://192.168.1.${index + 1}:17842/`);
  const candidates = getLocalPreviewEndpointCandidates(true, [advertised[0], ...advertised]);
  assert.equal(candidates.length, 8);
  assert.equal(candidates[0], "http://127.0.0.1:17842");
  assert.equal(candidates.filter(value => value === advertised[0]).length, 1);
});

test("session renewal refreshes customer payment choices and explains unavailable payment methods", () => {
  const app = read("../src/App.tsx");
  const api = read("../src/api.ts");
  const backend = read("../../../src/SmartPrint.Api/Program.cs");
  assert.match(api, /paymentOptions: \{ upiEnabled: boolean; upiId\?: string \| null; payeeName\?: string \| null; cashEnabled: boolean; instantPaymentEnabled: boolean \}/);
  assert.match(app, /paymentOptions:session\.paymentOptions/);
  assert.match(backend, /PaymentOptions = paymentOptions/);
  assert.equal((app.match(/Ask the shop to enable UPI or cash at the counter/g) ?? []).length, 2);
  assert.equal((app.match(/title=\{t\("No payment method available"\)\}/g) ?? []).length, 2);
  assert.equal((app.match(/title=\{t\("Cash at counter unavailable"\)\}/g) ?? []).length, 2);
});

test("contextual help supports outside-click and Escape dismissal", () => {
  const app = read("../src/App.tsx");
  assert.match(app, /document\.addEventListener\("pointerdown",dismissOutside\)/);
  assert.match(app, /event\.key==="Escape"/);
  assert.match(app, /aria-expanded=\{open\}/);
});


test("SmartPrint uses the full theme-aware brand lockup inside the app", () => {
  const component = read("../src/BrandLockup.tsx");
  const css = read("../src/styles.css");
  const light = read("../public/branding/smartprint-logo-light.svg");
  const dark = read("../public/branding/smartprint-logo-dark.svg");
  const app = read("../src/App.tsx");

  assert.match(component, /smartprint-logo-light\.svg/);
  assert.match(component, /smartprint-logo-dark\.svg/);
  assert.match(component, /smartprint-mark\.svg/);
  assert.doesNotMatch(component, /quantaedge-logo\.svg/,
    "The parent logo must not be inserted beside the SmartPrint wordmark.");
  assert.match(light, /fill="#7258E8">Print/);
  assert.match(light, /fill="#152038">Quanta/);
  assert.match(light, /fill="#F97316" stroke="#913B0B"[^>]*>Edge/);
  assert.match(dark, /fill="#F0F3FA">Smart/);
  assert.match(dark, /fill="#9B8CFF">Print/);
  assert.match(dark, /fill="#152038" stroke="#D7DEEE"/);
  assert.doesNotMatch(light, /<rect x="202"|<path d="M298 104/,
    "QuantaEdge must not sit on white, navy, blue, or pill-shaped backing panels.");
  assert.doesNotMatch(dark, /<rect x="202"|<path d="M298 104/,
    "Dark mode must not add a background behind QuantaEdge either.");
  assert.match(light, /font-size="27" fill="#152038">Quanta/);
  assert.match(dark, /font-size="27" fill="#152038" stroke="#D7DEEE"/);
  assert.match(dark, /fill="#F97316">Edge/);
  assert.match(css, /html\[data-theme="dark"\] \.brand-lockup-logo-dark/);
  assert.match(css, /app-shell\.sidebar-collapsed \.brand-lockup \.brand-mark-image/);
  assert.match(app, /<BrandLockup className="boot-brand-lockup" \/>/);
});

test("Android and Windows launchers use the clean icon-only identity and Smart Print app name", () => {
  const androidStrings = read("../../android/app/src/main/res/values/strings.xml");
  const androidForeground = read("../../android/app/src/main/res/drawable/ic_launcher_foreground.xml");
  const androidMonochrome = read("../../android/app/src/main/res/drawable/ic_launcher_monochrome.xml");
  const appIcon = read("../public/branding/smartprint-app-icon.svg");
  const manifest = JSON.parse(read("../public/manifest.webmanifest"));
  const tauri = JSON.parse(read("../../desktop/src-tauri/tauri.conf.json"));
  const desktopHtml = read("../../desktop/index.html");

  assert.match(androidStrings, /<string name="app_name">Smart Print<\/string>/);
  assert.doesNotMatch(androidForeground, /SmartPrint|QuantaEdge|<text/i);
  assert.doesNotMatch(androidMonochrome, /SmartPrint|QuantaEdge|<text/i);
  assert.doesNotMatch(appIcon, /<text|QuantaEdge/i);
  assert.equal(manifest.name, "Smart Print");
  assert.equal(manifest.short_name, "Smart Print");
  assert.equal(tauri.productName, "Smart Print");
  assert.equal(tauri.app.windows[0].title, "Smart Print");
  assert.match(desktopHtml, /<title>Smart Print<\/title>/);
});

test("SmartPrint and QuantaEdge lockup lettering has AA contrast in both themes", () => {
  const contrast = (foreground: string, background: string) => {
    const luminance = (hex: string) => {
      const channels = [0, 2, 4].map(offset => parseInt(hex.slice(offset + 1, offset + 3), 16) / 255)
        .map(channel => channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4);
      return channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722;
    };
    const [high, low] = [luminance(foreground), luminance(background)].sort((a, b) => b - a);
    return (high + 0.05) / (low + 0.05);
  };

  const pairs = [
    ["#152038", "#F4F6FA", "light Smart"],
    ["#7258E8", "#F4F6FA", "light Print"],
    ["#667085", "#F4F6FA", "light by"],
    ["#F0F3FA", "#141A25", "dark Smart"],
    ["#9B8CFF", "#141A25", "dark Print"],
    ["#AAB6CA", "#141A25", "dark by"],
    ["#152038", "#F5F7FC", "light Quanta"],
    ["#913B0B", "#F4F6FA", "light Edge outline"],
    ["#D7DEEE", "#141A25", "dark Quanta outline"],
    ["#F97316", "#141A25", "dark Edge"],
  ] as const;

  for (const [foreground, background, label] of pairs) {
    assert.ok(contrast(foreground, background) >= 4.5,
      label + " lettering must remain readable (WCAG AA); got " +
      contrast(foreground, background).toFixed(2) + ":1.");
  }
});


test("native Android toolbar follows the transparent SmartPrint by QuantaEdge lockup", () => {
  const activity = read("../../android/app/src/main/java/com/quantaedge/smartprint/MainActivity.kt");
  const lightColors = read("../../android/app/src/main/res/values/colors.xml");
  const darkColors = read("../../android/app/src/main/res/values-night/colors.xml");
  const start = activity.indexOf("val brandMeta = LinearLayout(this@MainActivity).apply {");
  const end = activity.indexOf("toolbarPageContext = TextView(this@MainActivity).apply {", start);
  assert.ok(start >= 0 && end > start, "The native toolbar must keep an explicit brand metadata row.");
  const brandMeta = activity.slice(start, end);

  assert.match(brandMeta, /text = AndroidCustomerLocale\.translate\(this@MainActivity, "by"\)/);
  assert.match(brandMeta, /SpannableString\("QuantaEdge"\)/);
  assert.match(brandMeta, /qp_parent_navy/);
  assert.match(brandMeta, /qp_parent_orange/);
  assert.match(brandMeta, /qp_parent_navy_outline/);
  assert.match(brandMeta, /qp_parent_orange_outline/);
  assert.doesNotMatch(brandMeta, /R\.drawable\.quantaedge_mark/,
    "The native SmartPrint lockup must not insert the QuantaEdge launcher symbol.");
  assert.doesNotMatch(brandMeta, /GradientDrawable|qp_parent_wordmark_bg|setPadding\(dp\(6\), dp\(3\)/,
    "The native QuantaEdge wordmark must sit on a transparent surface with no capsule.");
  for (const colors of [lightColors, darkColors]) {
    assert.match(colors, /qp_parent_navy_outline.*#D7DEEE/);
    assert.match(colors, /qp_parent_orange_outline.*#913B0B/);
    assert.doesNotMatch(colors, /qp_parent_wordmark_bg/);
  }
});


test("customer upload controls and selected-document preview reflow cleanly on narrow screens", () => {
  const css = read("../src/styles.css");
  assert.match(css, /\.customer-folder-defaults\s*\{[^}]*display:\s*grid[^}]*grid-template-columns:\s*repeat\(2,minmax\(0,1fr\)\)/s);
  assert.match(css, /\.customer-file-overrides:not\(\.customer-folder-advanced\)\s*\{[^}]*grid-template-columns:\s*repeat\(2,minmax\(0,1fr\)\)/s);
  assert.match(css, /\.customer-folder-defaults \.customer-choice,\s*\.customer-file-overrides:not\(\.customer-folder-advanced\) \.customer-choice\s*\{[^}]*white-space:\s*nowrap/s);
  assert.match(css, /\.customer-file-label\s*\{[^}]*height:\s*auto/s);
  assert.match(css, /\.customer-file-label > span\s*\{[^}]*overflow-wrap:\s*anywhere/s);
  assert.match(css, /\.customer-file-studio-button\s*\{[^}]*grid-column:\s*2/s);
  assert.match(css, /\.customer-file-preview iframe\s*\{[^}]*height:\s*clamp\(240px,60vh,480px\)/s);
});


test("QR station actions share one poster and scope PNG/JPG to file outputs", () => {
  const app = read("../src/App.tsx");
  const exporter = read("../src/qr-station-export.ts");
  const printPoster = read("../src/QrStationPrintDocument.tsx");
  const css = read("../src/styles.css");

  assert.ok(app.includes("Print / download QR poster"));
  assert.ok(app.includes("File format"));
  assert.ok(app.includes("Download and Share only · Print uses the poster as shown"));
  assert.ok(app.includes("Share poster"));
  assert.ok(!app.includes("Download or share QR image"));
  assert.ok(!app.includes("Prepare to share poster"));
  assert.ok(app.includes("onToggle={event=>{if(event.currentTarget.open)void prepareStationShare(station);}}"));
  assert.ok(app.includes("void prepareStationShare(station,format)"));
  assert.ok(app.includes("The preview above is the exact poster used for printing, downloading and sharing."));
  assert.ok(app.includes("permanent public link, not a customer session token"));
  assert.ok(app.includes("shareQrStationImage(file)"));
  assert.ok(app.includes("File sharing is not supported here, so the QR poster was downloaded instead."));
  assert.ok(app.includes("The image was not sent"));
  assert.ok(app.includes("Station link copied."));
  assert.ok(app.includes("Could not copy automatically"));
  assert.ok(app.includes("downloadQrStationImage(file)"));
  assert.ok(app.includes('document.getElementById("qr-station-"+station.id)'));
  assert.ok(app.includes('QRCode value={station.publicUrl??""}'));
  assert.ok(exporter.includes('width="2480" height="1748"'));
  assert.ok(exporter.includes("TEMPORARILY PAUSED"));
  assert.ok(exporter.includes("shareNavigator.canShare"));
  assert.ok(exporter.includes("image/jpeg"));
  assert.ok(printPoster.includes("buildQrStationArtworkSvg(artwork.options, artwork.qrSvgMarkup)"));
  assert.match(css, /\.qr-poster-format-row select\s*\{[^}]*height:\s*44px/s);
  assert.match(css, /\.qr-poster-action-buttons button:last-child\s*\{\s*grid-column:\s*1\/-1/s);
});

test("customer QR session recovery is tab-scoped and the previous order is explicitly read-only", () => {
  const app = read("../src/App.tsx");
  const api = read("../../../src/SmartPrint.Api/Program.cs");
  assert.ok(app.includes("qrtoprint.customer-previous-session:"));
  assert.ok(app.includes("qrtoprint.customer-previous-job:"));
  assert.ok(app.includes("From your earlier QR session"));
  assert.ok(app.includes("Read only"));
  assert.ok(app.includes("read-only"));
  const routeStart = api.indexOf('publicApi.MapGet("/jobs/{jobId:guid}/status"');
  assert.ok(routeStart >= 0, "The public per-job status route must exist.");
  const routeEnd = api.indexOf("publicApi.Map", routeStart + 20);
  const route = api.slice(routeStart, routeEnd > routeStart ? routeEnd : undefined);
  assert.ok(route.includes("CustomerSessionHistoryRules.CanReadStatus"));
  assert.ok(route.includes("item.CustomerSessionId == session.Id"));
  assert.ok(!route.includes("MapPost"), "The history grace period must not add write actions.");
});

test("customer status footer differentiates selected, uploading and previously uploaded files", () => {
  const app = read("../src/App.tsx");
  const status = read("../src/customer-upload-status.ts");
  assert.ok(app.includes("resolveCustomerUploadStatusMessage({"));
  assert.ok(status.includes("Uploading your documents"));
  assert.ok(status.includes("Files uploaded successfully"));
  assert.ok(status.includes("Review your selected files and upload"));
  assert.ok(status.includes("Choose documents or images to begin"));
});

test("shop order journey exposes single-file decisions and separates ready work from active work", () => {
  const page = read("../src/OrderJourneyPage.tsx");
  const css = read("../src/OrderJourney.module.css");
  assert.ok(page.includes('singleFileReviewJob?.status==="AWAITING_SHOP_APPROVAL"'));
  assert.ok(page.includes("Accept file"));
  assert.ok(page.includes("Reject file"));
  assert.ok(page.includes("readyForCollection"));
  assert.ok(css.includes(".miniAction{min-height:40px"));
  assert.ok(css.includes(".signalRow small{font-size:9px"));
});

test("shop media preview distinguishes loading, unsupported and failed media states", () => {
  const preview = read("../src/ShopDocumentPreviewSurface.tsx");
  assert.ok(preview.includes('data-preview-state={failed ? "failed"'));
  assert.ok(preview.includes("Loading preview"));
  assert.ok(preview.includes("access link may have expired"));
});


test("QR poster sharing is prebuilt on panel open and opens from one user action", () => {
  const app = read("../src/App.tsx");
  const handlerStart = app.indexOf("const sharePreparedStationImage=(station:QrStation)=>{");
  assert.ok(handlerStart >= 0, "The ready-to-share file must have a dedicated click handler.");
  const handlerEnd = app.indexOf("\n  useEffect(()=>{", handlerStart);
  const handler = app.slice(handlerStart, handlerEnd > handlerStart ? handlerEnd : undefined);
  assert.ok(handler.includes("void shareQrStationImage(file)"));
  assert.ok(!handler.includes("await "), "Image generation must finish before the Share click to preserve browser user activation.");
  assert.ok(app.includes("onToggle={event=>{if(event.currentTarget.open)void prepareStationShare(station);}}"),
    "Opening the action panel should prepare the selected format before the owner presses Share.");
  assert.ok(app.includes("Share poster"));
  assert.ok(app.includes("onClick={()=>sharePreparedStationImage(station)}"));
  assert.ok(app.includes("void prepareStationShare(station,format)"),
    "Changing PNG/JPG should refresh the cached file before it is shared.");
  assert.ok(app.includes("stationImageSignature(station,format)"),
    "Stale prepared artwork must not be shared after station details or file format change.");
  assert.ok(!app.includes("Prepare to share poster"));
});

test("shop PDF previews never leave an indefinite loading spinner when the browser viewer is slow", () => {
  const preview = read("../src/ShopDocumentPreviewSurface.tsx");
  const css = read("../src/styles.css");
  assert.ok(preview.includes("setTimeout(() => setSlow(true), 8_000)"));
  assert.ok(preview.includes('slow ? "slow" : "loading"'));
  assert.ok(preview.includes("Preview is taking longer than expected"));
  assert.ok(preview.includes("setSlow(false); setLoading(false)"), "A late viewer load must still clear the advisory state.");
  assert.ok(css.includes(".shop-document-preview-slow{"));
});


test("customer batch quote separates the total, included files, excluded files and optional price details", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");

  assert.match(app, /aria-label=\{t\("Batch quote summary"\)\}/);
  assert.match(app, /batchQuoteSummary/);
  assert.match(app, /customer-batch-quote-chip included/);
  assert.match(app, /customer-batch-quote-chip excluded/);
  assert.match(app, /customer-batch-quote-chip document/);
  assert.match(app, /customer-batch-quote-chip id-card/);
  assert.match(app, /customer-batch-quote-chip photo/);
  assert.match(app, /aria-label=\{t\("File-by-file prices"\)\}/);
  assert.match(app, /customer-batch-quote-line-amount/);
  assert.match(app, /quoteRows\.map\(entry=>/);
  assert.match(app, /batchQuoteNeedsRefresh/);
  assert.match(app, /batchQuoteTotalDisplay/);
  assert.match(app, /hasAcceptedQuoteLocked/);
  assert.match(app, /No accepted files have a current quote yet/);
  assert.match(app, /acceptedBatchRows/);
  assert.match(app, /Quote expired/);
  assert.match(app, /Quote needed/);
  assert.match(app, /<details className="customer-batch-quote-details">/);
  assert.match(app, /See price breakdown/);
  assert.match(app, /This is a quote, not a payment/);
  assert.match(css, /\.customer-batch-quote-lines>div\.customer-batch-quote-line\s*\{[^}]*grid-template-columns:\s*minmax\(0,1fr\) auto/s);
  assert.match(css, /\.customer-batch-quote-details\s*\{/);
  assert.match(css, /@media\(max-width:650px\)\s*\{[^}]*\.customer-batch-quote-card/s);
  assert.match(css, /@media\(max-width:380px\)\s*\{[^}]*\.customer-batch-quote-heading/s);
});

test("shop batch review communicates included and excluded choices, valid quotes and non-payment next steps", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");

  assert.match(app, /aria-label=\{t\("Batch review summary"\)\}/);
  assert.match(app, /Accepted value · valid quotes only/);
  assert.match(app, /Included files stay in one checkout/);
  assert.match(app, /See order status/);
  assert.match(app, /need a fresh quote/);
  assert.match(app, /Include this file in the customer's batch checkout/);
  assert.match(app, /Will be excluded/);
  assert.match(app, /Not charged/);
  assert.match(app, /source pages → \$\{outputSides\} output sides/);
  assert.match(app, /acceptedOutputSides/);
  assert.match(app, /ID-card A4 sheets/);
  assert.match(app, /photo A4 pages/);
  assert.match(app, /Document output mix/);
  assert.match(app, /Applying this review saves the file decisions\. It does not collect payment or send files to a printer\./);
  assert.match(app, /Save batch review/);
  assert.match(app, /<details className="batch-review-folder"/);
  assert.match(css, /\.batch-review-overview\s*\{/);
  assert.match(css, /\.batch-review-stats\s*>\.included/);
  assert.match(css, /\.batch-review-stats\s*>\.excluded/);
  assert.match(css, /\.batch-review-stats\s*>\.refresh/);
  assert.match(css, /\.batch-review-stats\s*>\.id-cards/);
  assert.match(css, /\.batch-review-stats\s*>\.photos/);
  assert.match(css, /\.batch-review-file-finance/);
  assert.match(css, /\.batch-review-next-step/);
  assert.match(css, /\.batch-review-toggle\{[^}]*min-height:40px/);
  assert.match(css, /\.batch-review-folder-head\{[^}]*min-height:44px/);
  assert.match(css, /\.batch-review-preview\{min-height:40px/);
  assert.ok(css.includes("@media(max-width:650px){"));
  assert.ok(css.includes(".batch-review-row{grid-template-columns:minmax(0,1fr) auto;"));
  assert.match(css, /html\[data-theme="dark"\] \.batch-review-overview/);
});


test("customer warnings and info use concise accessible notices with toolkit icons", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");

  assert.match(app, /function CustomerInlineNotice/);
  assert.match(app, /AlertTriangle:Info/);
  assert.match(app, /role=\{kind==="warning"\?"alert":"status"\}/);
  assert.match(app, /Files inside nested folders aren't included/);
  assert.match(app, /Only PDF, JPG and PNG files are supported/);
  assert.match(app, /identified by content\. Original filenames were kept/);
  assert.match(app, /Local transfer is not encrypted/);
  assert.match(app, /Tap Check shop Wi-Fi above and allow local-network access/);
  assert.match(css, /\.customer-inline-notice\.warning/);
  assert.match(css, /\.customer-inline-notice\.info/);
  assert.match(css, /\.customer-inline-notices \.customer-inline-notice/);
});


test("customer upload page uses a consistent responsive layout for every conditional panel", () => {
  const app = read("../src/App.tsx");
  const css = read("../src/styles.css");

  assert.match(css, /customer-print-flow \{\s*display:grid/);
  assert.match(css, /customer-print-flow > \* \{\s*min-width:0;\s*margin-block:0/);
  assert.match(css, /customer-print-flow \{[\s\S]*width:min\(100%,1040px\)/);
  assert.match(css, /customer-upload-progress>div \{[\s\S]*height:auto;[\s\S]*background:transparent/);
  assert.match(css, /customer-folder-group-head \{\s*display:grid/);
  assert.match(css, /customer-folder-file-row \{\s*display:grid/);
  assert.match(css, /customer-file-overrides \{\s*display:grid/);
  assert.match(css, /customer-upload-picker-grid \{\s*display:grid/);
  assert.match(css, /customer-file-preview iframe \{[\s\S]*max-width:100%/);
  assert.match(css, /@media\(max-width:760px\)/);
  assert.match(css, /@media\(max-width:650px\)/);
  assert.match(css, /@media\(max-width:420px\)/);
  assert.match(css, /@media\(prefers-reduced-motion:reduce\)/);
  assert.match(app, /aria-label=\{t\("Selected files and print settings"\)\}/);
  assert.match(app, /role="progressbar"/);
  assert.match(app, /aria-pressed=\{selectedFileIndex===index\}/);
  assert.match(app, /Local transfer unavailable\./);
  assert.match(app, /cloudAssistedPrintingEnabled\s*\?\s*"The shop computer isn't reachable on this Wi-Fi\. Choose Cloud-assisted · HTTPS to continue\."/);
  assert.match(app, /"The shop computer isn't reachable on this Wi-Fi\. Choose Secure queue · HTTPS to continue\."/);
  assert.match(app, /cloudAssistedPrintingEnabled\?"Cloud-assisted · HTTPS":"Secure queue · HTTPS"/);
  assert.match(app, /Boolean\(localAgent\?\.endpoints\.length\)&&message&&checkStatus/);
  assert.doesNotMatch(app, /title="Shop connection unavailable"/);
  assert.match(app, /CustomerInlineNotice kind="info" title=\{t\("Private Printing unavailable"\)\}/);
  assert.match(app, /The paired shop computer must be online and publish its encryption key/);
  assert.doesNotMatch(app, /className="customer-privacy-unavailable"/);
  assert.doesNotMatch(css, /customer-privacy-unavailable/);
});


test("native customer upload and nested payment states retain spacing and fit phone widths", () => {
  const css = read("../src/styles.css");

  assert.match(css, /customer-entry\.smartprint-native \.customer-print-flow \{\s*display:grid/);
  assert.match(css, /customer-entry \.customer-state-timeline>div>span \{[^}]*min-width:0/s);
  assert.match(css, /customer-upi-qr svg,[\s\S]*max-width:min\(100%,280px\)/);
  assert.match(css, /customer-batch-checkout-lines>div,[\s\S]*grid-template-columns:minmax\(0,1fr\) auto/);
  assert.match(css, /customer-batch-print-breakdown>div strong/);
  assert.match(css, /customer-session-complete \{\s*align-items:stretch;\s*flex-direction:column/);
});

 
test("customer upload progress counts confirmed files separately from failed and waiting transfers", () => {
  const app = read("../src/App.tsx");
  assert.match(app, /const uploadConfirmedCount=uploadProgress\?\.files\.filter\(file=>file\.status==="COMPLETED"\)\.length\?\?0;/);
  assert.match(app, /const uploadFailedCount=uploadProgress\?\.files\.filter\(file=>file\.status==="FAILED"\)\.length\?\?0;/);
  assert.match(app, /const uploadWaitingCount=uploadProgress\?\.files\.filter\(file=>file\.status==="WAITING_FOR_SHOP"\)\.length\?\?0;/);
  assert.match(app, /\{uploadConfirmedCount\} of \{uploadProgress\.total\} files uploaded/);
  assert.match(app, /Retry only failed files/);
  assert.doesNotMatch(app, /\{uploadProgress\.completed\} of \{uploadProgress\.total\} files complete/);
});


test("shop owners can only select online ready printer queues and new printers register through discovery", () => {
  const app = read("../src/App.tsx");
  const api = read("../../../src/SmartPrint.Api/Program.cs");

  assert.match(app, /function isPrinterReadyForSelection/);
  assert.match(app, /getPrinterReadinessReason\(printer, agents, now\)/);
  assert.match(app, /!printer\.isActive && isPrinterReadyForSelection\(printer, agents\)/);
  const printerAvailability = read("../src/printer-availability.ts");
  assert.match(printerAvailability, /agent\.status === "Online"/);
  assert.match(printerAvailability, /queueStatus === "ready" \|\| queueStatus === "busy"/);
  assert.match(printerAvailability, /hasRecentHeartbeat\(printer\.lastSeenUtc, now\)/);
  assert.match(printerAvailability, /if \(!printer\.isActive\) return "Not selected for new jobs"/);
  assert.match(app, /Adding a new printer/);
  assert.match(app, /Windows Settings → Printers & scanners, choose Add device/);
  assert.match(app, /pair that PC's SmartPrint Print Agent to this shop/);
  assert.match(app, /lists the queue automatically/);
  assert.match(app, /actionLabel=\{t\("Check Print Agent"\)\}/);
  assert.match(app, /onOpenAgent=\{\(\) => navAction\("Print Agent"\)\}/);
  assert.match(app, /use Select to add a queue without replacing anything/);
  assert.ok(app.includes("setPendingReplacement(printer);") && app.includes('setReplacePrinterId("");'));
  assert.doesNotMatch(app, /Add manually|function PrinterModal|Register manually \(advanced\)/);

  assert.match(api, /PrinterSelectionRules\.CanSelect/);
  assert.match(api, /PrintDispatchReassignmentRules\.CanReassignBeforeSpoolerSubmission/);
  assert.match(api, /awaitingAgentDispatchCanBeReassigned/);
  assert.match(api, /No selected printer is being replaced/);
  assert.match(api, /code = "printer_already_selected"/);
  const orderJourney = read("../src/OrderJourneyPage.tsx");
  assert.match(orderJourney, /expiredAgentLease/);
  assert.match(orderJourney, /lease expired before it finished receiving this file/);
  assert.match(orderJourney, /awaitingAgentDispatchCanBeReassigned/);
  assert.match(orderJourney, /has not been submitted to Windows yet/);
  assert.match(orderJourney, /localDocumentNeedsOriginalAgent/);
  assert.match(orderJourney, /printer\.agentDeviceId===localDocumentAgentId/);
  assert.match(orderJourney, /printers on other computers cannot receive this local-only file/);
  assert.match(app, /Files stored only on the original Windows computer stay there/);
  assert.equal((api.match(/var queueJobsUnderLock = await db\.PrintJobs\.FromSqlInterpolated/g) ?? []).length, 2,
    "Both replacement and deselection must serialize against Agent queue claims.");
  assert.equal((api.match(/FOR UPDATE/g) ?? []).length >= 4, true,
    "Printer swaps and job reassignment must use row locks before changing printer ownership.");
  assert.equal((api.match(/var partiallyCompletedBatchJobNumber/g) ?? []).length, 2,
    "Both replacement and ordinary deselection must protect partially completed batches.");
  assert.equal((api.match(/code = "printer_batch_output_locked"/g) ?? []).length, 2);
});

test("Android shell and offline Photo Studio keep uniform dark and light surfaces without mixed cards", () => {
  const css = read("../src/styles.css");
  const entry = read("../src/PrivatePhotoStudioEntry.tsx");
  const nightColors = read("../../android/app/src/main/res/values-night/colors.xml");
  const lightColors = read("../../android/app/src/main/res/values/colors.xml");
  const mainActivity = read("../../android/app/src/main/java/com/quantaedge/smartprint/MainActivity.kt");

  assert.match(css, /\.private-photo-studio-entry\.dark,\s*html\[data-theme="dark"\] \.private-photo-studio-entry\s*\{[^}]*--surface:\s*#0c0f16[^}]*--card:\s*#141a25/s);
  assert.match(css, /html\[data-theme="dark"\] \.customer-entry\.smartprint-native \.customer-entry-card\s*\{\s*background:\s*transparent;/s);
  assert.match(entry, /var\(--accent-button,/);
  assert.match(entry, /var\(--danger,/);

  assert.match(nightColors, /qp_hero_start.*#1F2947/);
  assert.match(nightColors, /qp_shop_action_surface.*#1E273B/);
  assert.match(nightColors, /qp_button_secondary.*#1E273B/);
  assert.match(lightColors, /qp_button_secondary.*#FFFFFF/);
  assert.doesNotMatch(nightColors, /qp_hero_start.*#EFF8FF/);
  assert.doesNotMatch(nightColors, /qp_shop_action_surface.*#F1F4FA/);

  assert.match(mainActivity, /SmartPrintThemeWebBootstrap\.syncFromNativeScript\(\)/);
  assert.match(mainActivity, /isOfflinePhotoStudioPageUrl\(url\)/);
  assert.match(mainActivity, /qp_button_secondary/);
});
