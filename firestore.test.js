const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "merchant_alice_001";
const BOB_UID = "merchant_bob_002";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function validOutletPayload(uid, ts) {
  return {
    userId: uid,
    name: "Indiranagar Flagship",
    code: "BLR-01",
    city: "Bengaluru",
    address: "100 Feet Road, Indiranagar",
    gstin: "29ABCDE1234F1Z5",
    defaultTaxRateBps: 1800,
    active: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validTransactionPayload(uid, ts) {
  return {
    userId: uid,
    outletId: "outlet_1",
    outletName: "Indiranagar Flagship",
    amountPaise: 45000,
    currency: "INR",
    payerName: "Aarav Mehta",
    payerVpa: "aarav@okicici",
    upiApp: "Google Pay",
    utrNumber: "433912849102",
    rawSnippet: "Received Rs.450.00 from Aarav Mehta via UPI",
    status: "SUCCESS",
    sourceMode: "NOTIFICATION",
    accountingProvider: "NONE",
    createdAt: ts,
    updatedAt: ts,
  };
}

function validInvoicePayload(uid, ts) {
  return {
    userId: uid,
    invoiceNumber: "INV-2026-0001",
    outletId: "outlet_1",
    outletName: "Indiranagar Flagship",
    outletGstin: "29ABCDE1234F1Z5",
    customerName: "Aarav Mehta",
    subtotalPaise: 38136,
    taxRateBps: 1800,
    cgstPaise: 3432,
    sgstPaise: 3432,
    igstPaise: 0,
    totalPaise: 45000,
    taxMode: "INTRA_STATE",
    status: "ISSUED",
    transactionId: "txn_1",
    accountingProvider: "NONE",
    createdAt: ts,
    updatedAt: ts,
  };
}

function validSyncLogPayload(uid, ts) {
  return {
    userId: uid,
    provider: "QUICKBOOKS",
    action: "SYNC_BATCH",
    outletId: "outlet_1",
    outletName: "Indiranagar Flagship",
    recordCount: 3,
    totalAmountPaise: 125000,
    status: "SUCCESS",
    externalReference: "QB-BATCH-1001",
    message: "Synced 3 receipts to QuickBooks Online",
    createdAt: ts,
  };
}

// --- 1. Unauthenticated access denied across all collections ---
test("Unauthenticated users cannot read or write any PayChime collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);

  await assertFails(unauthDb.collection(`users/${ALICE_UID}/outlets`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/transactions`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/invoices`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/sync_logs`).get());

  await assertFails(
    unauthDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_1")
      .set(validOutletPayload(ALICE_UID, past))
  );
  await assertFails(
    unauthDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .set(validTransactionPayload(ALICE_UID, past))
  );
});

// --- 2. Cross-user isolation ---
test("Merchant Bob cannot read, list, create, update, or delete Alice's data", async () => {
  const past = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_1")
      .set(validOutletPayload(ALICE_UID, past));
    await adminDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .set(validTransactionPayload(ALICE_UID, past));
    await adminDb
      .collection(`users/${ALICE_UID}/invoices`)
      .doc("inv_1")
      .set(validInvoicePayload(ALICE_UID, past));
    await adminDb
      .collection(`users/${ALICE_UID}/sync_logs`)
      .doc("log_1")
      .set(validSyncLogPayload(ALICE_UID, past));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection(`users/${ALICE_UID}/outlets`).get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/outlets`).doc("outlet_1").get());
  await assertFails(
    bobDb.collection(`users/${ALICE_UID}/outlets`).doc("outlet_1").update({ name: "Hijacked" })
  );
  await assertFails(bobDb.collection(`users/${ALICE_UID}/transactions`).get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/invoices`).doc("inv_1").get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/sync_logs`).doc("log_1").delete());
});

// --- 3. Outlets CRUD & Shadow-field/Immutability Guards ---
test("Owner can create, list, update, and delete outlets; invalid/ghost fields rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_1")
      .set(validOutletPayload(ALICE_UID, created))
  );
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/outlets`).get());

  // Valid partial update (preserving createdAt and userId)
  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_1")
      .update({
        name: "Indiranagar Main Counter",
        posPrinterName: "Thermal-58mm-POS",
        posPrinterAddress: "AA:BB:CC:DD:EE:FF",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject ghost field ("id" or "isAdmin") on create
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_ghost")
      .set({
        ...validOutletPayload(ALICE_UID, created),
        id: "outlet_ghost",
      })
  );

  // Reject tampered future timestamp
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_future")
      .set(validOutletPayload(ALICE_UID, new Date(Date.now() + 60000)))
  );

  // Reject mutating immutable createdAt
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/outlets`)
      .doc("outlet_1")
      .update({
        createdAt: new Date(Date.now() - 500),
        updatedAt: new Date(Date.now() - 500),
      })
  );

  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/outlets`).doc("outlet_1").delete());
});

// --- 4. Transactions CRUD, Action-based updates & Terminal State Lock ---
test("Transactions support invoice linking, accounting reconciliation, and lock REFUNDED state", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .set(validTransactionPayload(ALICE_UID, created))
  );

  // Action 1: Link invoice
  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .update({
        invoiceId: "inv_1",
        updatedAt: new Date(Date.now() - 2000),
      })
  );

  // Action 2: Reconcile to QuickBooks
  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .update({
        status: "RECONCILED",
        accountingProvider: "QUICKBOOKS",
        accountingExternalId: "QB-SR-991",
        updatedAt: new Date(Date.now() - 1500),
      })
  );

  // Reject mutating amountPaise (immutable financial record)
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .update({
        amountPaise: 999999,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Action 3: Mark refunded (terminal state)
  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .update({
        status: "REFUNDED",
        updatedAt: new Date(Date.now() - 900),
      })
  );

  // Terminal state lock: cannot update once REFUNDED
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/transactions`)
      .doc("txn_1")
      .update({
        status: "SUCCESS",
        updatedAt: new Date(Date.now() - 500),
      })
  );
});

// --- 5. Invoices & Sync Logs ---
test("Invoices allow accounting sync and lock VOID state; sync_logs are append-only", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/invoices`)
      .doc("inv_1")
      .set(validInvoicePayload(ALICE_UID, created))
  );

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/invoices`)
      .doc("inv_1")
      .update({
        status: "SYNCED",
        accountingProvider: "XERO",
        accountingExternalId: "XERO-INV-442",
        updatedAt: new Date(Date.now() - 2000),
      })
  );

  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/invoices`)
      .doc("inv_1")
      .update({
        status: "VOID",
        notes: "Duplicate entry",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // VOID is terminal
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/invoices`)
      .doc("inv_1")
      .update({
        status: "ISSUED",
        updatedAt: new Date(Date.now() - 500),
      })
  );

  // Sync logs: create succeeds, update fails (immutable audit log)
  await assertSucceeds(
    aliceDb
      .collection(`users/${ALICE_UID}/sync_logs`)
      .doc("log_1")
      .set(validSyncLogPayload(ALICE_UID, created))
  );
  await assertFails(
    aliceDb
      .collection(`users/${ALICE_UID}/sync_logs`)
      .doc("log_1")
      .update({ status: "FAILED" })
  );
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/sync_logs`).get());
});
