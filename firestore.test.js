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

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function todoCollection(db, uid) {
  return db.collection("users").doc(uid).collection("todos");
}

function validTodoPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Finish Material 3 To-Do App",
    done: false,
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

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(todoCollection(unauthDb, ALICE_UID).get());
  await assertFails(todoCollection(unauthDb, ALICE_UID).doc("todo_1").get());
  await assertFails(
    todoCollection(unauthDb, ALICE_UID)
      .doc("todo_1")
      .set(validTodoPayload(ALICE_UID))
  );
});

test("Authenticated owner: list empty subcollection, create, toggle done, edit title, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Mirrors Kotlin repository query on empty subcollection
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID).orderBy("createdAt", "desc").get()
  );

  // Mirrors Kotlin addTodo() create payload (no @DocumentId `id` field)
  const created = new Date(Date.now() - 10000);
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID)
      .doc("todo_1")
      .set(validTodoPayload(ALICE_UID, { createdAt: created, updatedAt: created }))
  );

  // Mirrors Kotlin observeTodos() query with documents present
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID).orderBy("createdAt", "desc").get()
  );

  // Mirrors Kotlin toggleTodo() partial update
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID).doc("todo_1").update({
      done: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Mirrors Kotlin updateTodoTitle() partial update
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID).doc("todo_1").update({
      title: "Ship polished To-Do App",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Mirrors Kotlin deleteTodo()
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID).doc("todo_1").delete()
  );
});

test("Cross-user isolation: Bob cannot read, create, update, or delete Alice's todos", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await todoCollection(context.firestore(), ALICE_UID)
      .doc("alice_todo")
      .set(validTodoPayload(ALICE_UID));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(todoCollection(bobDb, ALICE_UID).get());
  await assertFails(todoCollection(bobDb, ALICE_UID).doc("alice_todo").get());
  await assertFails(
    todoCollection(bobDb, ALICE_UID)
      .doc("bob_injected")
      .set(validTodoPayload(BOB_UID))
  );
  await assertFails(
    todoCollection(bobDb, ALICE_UID).doc("alice_todo").update({
      done: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    todoCollection(bobDb, ALICE_UID).doc("alice_todo").delete()
  );
});

test("Validation & Red Team: rejects blank title, oversized title, ghost fields, @DocumentId id, future timestamps, and immutable mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Blank/whitespace-only title rejected
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("blank_title")
      .set(validTodoPayload(ALICE_UID, { title: "   " }))
  );

  // Oversized title (> 200 chars) rejected
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("long_title")
      .set(validTodoPayload(ALICE_UID, { title: "a".repeat(201) }))
  );

  // Redundant @DocumentId `id` key rejected on create
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("extra_id")
      .set(validTodoPayload(ALICE_UID, { id: "extra_id" }))
  );

  // Ghost field injection rejected on create
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("ghost_create")
      .set(validTodoPayload(ALICE_UID, { isAdmin: true }))
  );

  // Identity spoofing (mismatched userId) rejected on create
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("spoof_uid")
      .set(validTodoPayload(BOB_UID))
  );

  // Future timestamp rejected on create
  await assertFails(
    todoCollection(aliceDb, ALICE_UID)
      .doc("future_ts")
      .set(
        validTodoPayload(ALICE_UID, {
          createdAt: new Date(Date.now() + 60000),
          updatedAt: new Date(Date.now() + 60000),
        })
      )
  );

  // Seed a valid document for update security tests
  await assertSucceeds(
    todoCollection(aliceDb, ALICE_UID)
      .doc("valid_todo")
      .set(validTodoPayload(ALICE_UID, { createdAt: created, updatedAt: created }))
  );

  // Reject mutating immutable createdAt
  await assertFails(
    todoCollection(aliceDb, ALICE_UID).doc("valid_todo").update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject mutating immutable userId
  await assertFails(
    todoCollection(aliceDb, ALICE_UID).doc("valid_todo").update({
      userId: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field on update (Shadow Update Test)
  await assertFails(
    todoCollection(aliceDb, ALICE_UID).doc("valid_todo").update({
      done: true,
      isVerified: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject value poisoning (wrong type for done)
  await assertFails(
    todoCollection(aliceDb, ALICE_UID).doc("valid_todo").update({
      done: "yes",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
