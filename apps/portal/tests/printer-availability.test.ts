import assert from "node:assert/strict";
import test from "node:test";
import type { AgentDevice, PrinterDevice } from "../src/api.ts";
import { getPrinterAvailabilityReason, getPrinterReadinessReason, isPrinterAvailableForShop } from "../src/printer-availability.ts";

const now = Date.parse("2026-11-20T12:00:00Z");
const recent = new Date(now - 15_000).toISOString();
const stale = new Date(now - 180_000).toISOString();

function agent(overrides: Partial<AgentDevice> = {}): AgentDevice {
  return {
    id: "agent-1", deviceName: "Shop PC", status: "Online",
    createdUtc: recent, lastSeenUtc: recent, printerCount: 1,
    ...overrides
  };
}
function printer(overrides: Partial<PrinterDevice> = {}): PrinterDevice {
  return {
    id: "printer-1", displayName: "USB Printer", manufacturer: "Test",
    model: "Test driver", connectionType: "WindowsQueue", outputMode: "PHYSICAL",
    capabilitiesJson: "{}", status: "Ready", isActive: true, isDefault: true,
    agentDeviceId: "agent-1", lastSeenUtc: recent,
    ...overrides
  };
}

test("physical queues are available only when Agent and Windows queue are fresh and Ready or Busy", () => {
  assert.equal(isPrinterAvailableForShop(printer(), [agent()], now), true);
  assert.equal(isPrinterAvailableForShop(printer({ status: "Busy" }), [agent()], now), true);
  assert.equal(isPrinterAvailableForShop(printer({ status: "ready" }), [agent()], now), true);
  assert.equal(isPrinterAvailableForShop(printer({ status: "busy" }), [agent()], now), true);
  assert.equal(getPrinterAvailabilityReason(printer({ status: "Offline" }), [agent()], now), "Windows queue reports offline");
  assert.equal(getPrinterAvailabilityReason(printer({ status: "Paused" }), [agent()], now), "Windows queue reports paused");
  assert.equal(getPrinterAvailabilityReason(printer({ lastSeenUtc: stale }), [agent()], now), "Windows printer queue has not reported recently");
});

test("an online shop computer does not make a stale or revoked Agent look available", () => {
  assert.equal(getPrinterAvailabilityReason(printer(), [agent({ lastSeenUtc: stale })], now), "Shop computer offline");
  assert.equal(getPrinterAvailabilityReason(printer(), [agent({ status: "Offline" })], now), "Shop computer offline");
  assert.equal(getPrinterAvailabilityReason(printer(), [agent({ revokedUtc: recent })], now), "Shop computer offline");
});

test("unselected but ready queues remain eligible for the owner to select", () => {
  const candidate = printer({ isActive: false });
  assert.equal(getPrinterAvailabilityReason(candidate, [agent()], now), "Not selected for new jobs");
  assert.equal(getPrinterReadinessReason(candidate, [agent()], now), null);
  assert.equal(isPrinterAvailableForShop(candidate, [agent()], now), false);
});

test("unsupported virtual queues are available by default when Agent and Windows readiness are valid", () => {
  const virtual = printer({ connectionType: "IPP", outputMode: "UNSUPPORTED_VIRTUAL" });
  assert.equal(getPrinterReadinessReason(virtual, [agent()], now), null);
  assert.equal(isPrinterAvailableForShop(virtual, [agent()], now), true);
});

test("a platform hold blocks virtual queues without changing the shop selection", () => {
  const held = printer({
    connectionType: "IPP",
    outputMode: "UNSUPPORTED_VIRTUAL",
    isPlatformHeld: true
  });
  assert.equal(held.isActive, true);
  assert.equal(getPrinterReadinessReason(held, [agent()], now), "This printer is on a platform hold.");
  assert.equal(getPrinterAvailabilityReason(held, [agent()], now), "This printer is on a platform hold.");
  assert.equal(isPrinterAvailableForShop(held, [agent()], now), false);
});


test("IPP physical queues use the same live Windows readiness contract as USB printers", () => {
  const ipp = printer({ connectionType: "IPP", outputMode: "PHYSICAL" });
  assert.equal(isPrinterAvailableForShop(ipp, [agent()], now), true);
  assert.equal(getPrinterAvailabilityReason({ ...ipp, status: "Offline" }, [agent()], now), "Windows queue reports offline");
  assert.equal(getPrinterAvailabilityReason({ ...ipp, lastSeenUtc: stale }, [agent()], now), "Windows printer queue has not reported recently");
});

test("virtual queues retain virtual identity and use the normal Windows readiness checks", () => {
  const virtual = printer({ connectionType: "IPP", outputMode: "UNSUPPORTED_VIRTUAL" });
  assert.equal(getPrinterReadinessReason(virtual, [agent()], now), null);
  assert.equal(getPrinterReadinessReason({ ...virtual, status: "Offline" }, [agent()], now), "Windows queue reports offline");
  assert.equal(getPrinterReadinessReason({ ...virtual, lastSeenUtc: stale }, [agent()], now), "Windows printer queue has not reported recently");
});

test("PDF Export is ready independently of physical Windows queue status when the Agent is online", () => {
  assert.equal(isPrinterAvailableForShop(printer({ outputMode: "PDF_EXPORT" }), [agent()], now), true);
  assert.equal(getPrinterAvailabilityReason(printer({ outputMode: "PDF_EXPORT", lastSeenUtc: null }), [agent()], now), null);
  assert.equal(getPrinterAvailabilityReason(printer({ outputMode: "PDF_EXPORT", lastSeenUtc: stale }), [agent()], now), null);
  assert.equal(getPrinterAvailabilityReason(printer({ outputMode: "PDF_EXPORT", status: "Offline" }), [agent()], now), null);
  assert.equal(getPrinterAvailabilityReason(printer({ outputMode: "PDF_EXPORT" }), [agent({ lastSeenUtc: stale })], now), "Shop computer offline");
});

test("Busy is presented as activity, not mislabeled as Ready", async () => {
  const { getPrinterQueueStatusKind } = await import("../src/printer-availability.ts");
  assert.equal(getPrinterQueueStatusKind("Ready"), "ready");
  assert.equal(getPrinterQueueStatusKind("Busy"), "busy");
  assert.equal(getPrinterQueueStatusKind(" busy "), "busy");
  assert.equal(getPrinterQueueStatusKind("Offline"), "attention");
  assert.equal(getPrinterQueueStatusKind(null), "attention");
});
