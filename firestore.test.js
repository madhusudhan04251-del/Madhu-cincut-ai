const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validEditPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Golden Hour Coastline Edit",
    vibeSummary: "Warm sunset motion paired with 4 matching beach stills.",
    musicPrompt: "Upbeat lo-fi synthwave sunset drive",
    musicBlueprintSummary: "118 BPM • F Major • Warm Analog Pad + Punchy Kick",
    targetResolution: "UHD_4K",
    aspectRatio: "PORTRAIT_9_16",
    totalDurationSec: 22,
    selectedPhotoCount: 4,
    bpm: 118,
    watermarkFree: true,
    exportedFileUri: "content://media/external/video/media/1042",
    exportedDisplayName: "CineCutAI_20261217_4K.mp4",
    status: "COMPLETED",
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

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

test("Unauthenticated user cannot read or write edits", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("edits").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("edits").doc("edit_1").set(validEditPayload(ALICE_UID))
  );
});

test("Owner can create, read, list, partially update, and delete valid edits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("edits");

  await assertSucceeds(col.doc("edit_1").set(validEditPayload(ALICE_UID)));
  await assertSucceeds(col.get());
  await assertSucceeds(col.doc("edit_1").get());

  await assertSucceeds(
    col.doc("edit_1").update({
      title: "Golden Hour 4K Master",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(col.doc("edit_1").delete());
});

test("Cross-user access is strictly denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(BOB_UID).collection("edits").doc("bob_edit").set(validEditPayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("edits").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("edits").doc("bob_edit").get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("edits").doc("bob_edit").update({
      title: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("edits").doc("alice_forged").set(validEditPayload(ALICE_UID)));
});

test("Rejects @DocumentId id field, ghost fields, future timestamps, watermarked flag, and immutable mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("edits");

  await assertFails(col.doc("edit_bad_id").set(validEditPayload(ALICE_UID, { id: "edit_bad_id" })));
  await assertFails(col.doc("edit_ghost").set(validEditPayload(ALICE_UID, { isPro: true })));
  await assertFails(col.doc("edit_watermark").set(validEditPayload(ALICE_UID, { watermarkFree: false })));
  await assertFails(
    col.doc("edit_future").set(validEditPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) }))
  );

  await assertSucceeds(col.doc("edit_ok").set(validEditPayload(ALICE_UID)));
  await assertFails(
    col.doc("edit_ok").update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    col.doc("edit_ok").update({
      bpm: 140,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});
