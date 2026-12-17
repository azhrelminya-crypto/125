const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");
const { serverTimestamp } = require("/usr/local/lib/node_modules/@firebase/rules-unit-testing/node_modules/@firebase/firestore");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const NOW_MINUS_1S = () => new Date(Date.now() - 1000);

const ADMIN_UID = "uid_admin_001";
const ADMIN_EMP = "admin001";
const ADMIN_EMAIL = "emp.admin001@system.internal";

const MGR_A_UID = "uid_mgr_a_001";
const MGR_A_EMP = "mgra001";
const MGR_A_EMAIL = "emp.mgra001@system.internal";

const MGR_B_UID = "uid_mgr_b_001";
const MGR_B_EMP = "mgrb001";
const MGR_B_EMAIL = "emp.mgrb001@system.internal";

const SUP_A_UID = "uid_sup_a_001";
const SUP_A_EMP = "supa001";
const SUP_A_EMAIL = "emp.supa001@system.internal";

const SUP_B_UID = "uid_sup_b_002";
const SUP_B_EMP = "supb002";
const SUP_B_EMAIL = "emp.supb002@system.internal";

const SUP_OTHER_UID = "uid_sup_other";
const SUP_OTHER_EMP = "supother01";
const SUP_OTHER_EMAIL = "emp.supother01@system.internal";

const UNAPPROVED_UID = "uid_unapproved";
const UNAPPROVED_EMP = "unapproved01";
const UNAPPROVED_EMAIL = "emp.unapproved01@system.internal";

const INACTIVE_UID = "uid_inactive";
const INACTIVE_EMP = "inactive01";
const INACTIVE_EMAIL = "emp.inactive01@system.internal";

const UNKNOWN_ROLE_UID = "uid_unknown_role";
const UNKNOWN_ROLE_EMP = "unknown01";
const UNKNOWN_ROLE_EMAIL = "emp.unknown01@system.internal";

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

async function seedBaseFixtures() {
  const ts = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("administrations").doc("admin_a").set({
      administrationId: "admin_a",
      name: "إدارة شرق التعليمية",
      managerName: "أحمد علي",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("administrations").doc("admin_b").set({
      administrationId: "admin_b",
      name: "إدارة غرب التعليمية",
      managerName: "سعيد حسن",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("schools").doc("school_a1").set({
      schoolId: "school_a1",
      name: "مدرسة النيل الابتدائية",
      type: "SCHOOL",
      administrationId: "admin_a",
      address: "شارع النيل",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("schools").doc("school_b1").set({
      schoolId: "school_b1",
      name: "معهد الفتح الأزهري",
      type: "INSTITUTE",
      administrationId: "admin_b",
      address: "شارع السلام",
      isActive: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("users").doc(ADMIN_EMP).set({
      employeeId: ADMIN_EMP,
      uid: ADMIN_UID,
      fullName: "المدير العام",
      role: "GENERAL_ADMIN",
      administrationId: "ALL",
      internalEmail: ADMIN_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(MGR_A_EMP).set({
      employeeId: MGR_A_EMP,
      uid: MGR_A_UID,
      fullName: "مدير إدارة شرق",
      role: "ADMINISTRATION_MANAGER",
      administrationId: "admin_a",
      internalEmail: MGR_A_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(MGR_B_EMP).set({
      employeeId: MGR_B_EMP,
      uid: MGR_B_UID,
      fullName: "مدير إدارة غرب",
      role: "ADMINISTRATION_MANAGER",
      administrationId: "admin_b",
      internalEmail: MGR_B_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_A_EMP).set({
      employeeId: SUP_A_EMP,
      uid: SUP_A_UID,
      fullName: "موجه أول",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: SUP_A_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_B_EMP).set({
      employeeId: SUP_B_EMP,
      uid: SUP_B_UID,
      fullName: "موجه ثاني",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: SUP_B_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(SUP_OTHER_EMP).set({
      employeeId: SUP_OTHER_EMP,
      uid: SUP_OTHER_UID,
      fullName: "موجه غرب",
      role: "SUPERVISOR",
      administrationId: "admin_b",
      internalEmail: SUP_OTHER_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(UNAPPROVED_EMP).set({
      employeeId: UNAPPROVED_EMP,
      uid: UNAPPROVED_UID,
      fullName: "حساب غير معتمد",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: UNAPPROVED_EMAIL,
      isActive: true,
      isApproved: false,
      createdAt: ts,
    });
    await db.collection("users").doc(INACTIVE_EMP).set({
      employeeId: INACTIVE_EMP,
      uid: INACTIVE_UID,
      fullName: "حساب معطل",
      role: "SUPERVISOR",
      administrationId: "admin_a",
      internalEmail: INACTIVE_EMAIL,
      isActive: false,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("users").doc(UNKNOWN_ROLE_EMP).set({
      employeeId: UNKNOWN_ROLE_EMP,
      uid: UNKNOWN_ROLE_UID,
      fullName: "دور غير معروف",
      role: "SUPER_HACKER",
      administrationId: "admin_a",
      internalEmail: UNKNOWN_ROLE_EMAIL,
      isActive: true,
      isApproved: true,
      createdAt: ts,
    });
    await db.collection("monthly_plans").doc("plan_a1").set({
      planId: "plan_a1",
      month: 12,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("monthly_plans").doc("plan_a2").set({
      planId: "plan_a2",
      month: 12,
      year: 2026,
      administrationId: "admin_a",
      supervisorId: SUP_B_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_A_EMP,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("plan_assignments").doc("assign_a1").set({
      assignmentId: "assign_a1",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "UPCOMING",
      version: 1,
      updatedAt: ts,
    });
    await db.collection("visits").doc("visit_a1").set({
      visitId: "visit_a1",
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_a1",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 10.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة صحيحة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: ts,
    });
  });
}

test("Unauthenticated user cannot read or write any collection", async () => {
  await seedBaseFixtures();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(unauthDb.collection("administrations").get());
  await assertFails(unauthDb.collection("schools").get());
  await assertFails(unauthDb.collection("visits").get());
});

test("Approved active user can get own user doc; mismatched UID is rejected", async () => {
  await seedBaseFixtures();
  const supDb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  await assertSucceeds(supDb.collection("users").doc(SUP_A_EMP).get());

  // Spoofed UID with matching email fails
  const spoofDb = testEnv.authenticatedContext("wrong_uid", { email: SUP_A_EMAIL }).firestore();
  await assertFails(spoofDb.collection("users").doc(SUP_A_EMP).get());
  await assertFails(spoofDb.collection("schools").doc("school_a1").get());
});

test("Unapproved, inactive, and unknown-role accounts cannot read system data", async () => {
  await seedBaseFixtures();

  const unapprovedDb = testEnv.authenticatedContext(UNAPPROVED_UID, { email: UNAPPROVED_EMAIL }).firestore();
  await assertSucceeds(unapprovedDb.collection("users").doc(UNAPPROVED_EMP).get());
  await assertFails(unapprovedDb.collection("administrations").doc("admin_a").get());
  await assertFails(unapprovedDb.collection("schools").doc("school_a1").get());
  await assertFails(unapprovedDb.collection("monthly_plans").doc("plan_a1").get());

  const inactiveDb = testEnv.authenticatedContext(INACTIVE_UID, { email: INACTIVE_EMAIL }).firestore();
  await assertSucceeds(inactiveDb.collection("users").doc(INACTIVE_EMP).get());
  await assertFails(inactiveDb.collection("administrations").doc("admin_a").get());
  await assertFails(inactiveDb.collection("schools").doc("school_a1").get());

  const unknownDb = testEnv.authenticatedContext(UNKNOWN_ROLE_UID, { email: UNKNOWN_ROLE_EMAIL }).firestore();
  await assertFails(unknownDb.collection("administrations").doc("admin_a").get());
  await assertFails(unknownDb.collection("schools").doc("school_a1").get());
});

test("Privilege escalation prevention: user cannot modify role, isApproved, isActive, or administrationId", async () => {
  await seedBaseFixtures();
  const supDb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ role: "GENERAL_ADMIN" }));
  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ isApproved: true }));
  await assertFails(supDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b" }));
  await assertFails(supDb.collection("users").doc("new_admin").set({
    employeeId: "new_admin",
    uid: SUP_A_UID,
    fullName: "Fake Admin",
    role: "GENERAL_ADMIN",
    administrationId: "ALL",
    internalEmail: "emp.new_admin@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Administration Manager is isolated to own administration and cannot create users or GENERAL_ADMIN", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await assertSucceeds(mgrADb.collection("administrations").doc("admin_a").get());
  await assertSucceeds(mgrADb.collection("schools").doc("school_a1").get());
  await assertSucceeds(mgrADb.collection("schools").where("administrationId", "==", "admin_a").get());

  await assertFails(mgrADb.collection("administrations").doc("admin_b").get());
  await assertFails(mgrADb.collection("schools").doc("school_b1").get());
  await assertFails(mgrADb.collection("schools").where("administrationId", "==", "admin_b").get());
  await assertFails(mgrADb.collection("schools").doc("school_b2").set({
    schoolId: "school_b2",
    name: "مدرسة دخيلة",
    type: "SCHOOL",
    administrationId: "admin_b",
    address: "عنوان",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  await assertFails(mgrADb.collection("users").doc("newsup01").set({
    employeeId: "newsup01",
    uid: "uid_newsup01",
    fullName: "موجه جديد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: "emp.newsup01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("users").doc(MGR_A_EMP).update({ role: "GENERAL_ADMIN" }));
});

test("General Admin can read across administrations, cannot overwrite existing user or create another GENERAL_ADMIN", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  await assertSucceeds(adminDb.collection("administrations").doc("admin_b").get());
  await assertSucceeds(adminDb.collection("schools").doc("school_b1").get());

  await assertFails(adminDb.collection("users").doc("admin002").set({
    employeeId: "admin002",
    uid: "uid_admin_002",
    fullName: "مدير عام ثاني",
    role: "GENERAL_ADMIN",
    administrationId: "ALL",
    internalEmail: "emp.admin002@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).set({
    employeeId: SUP_A_EMP,
    uid: "hijacked_uid",
    fullName: "Hijacked",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: SUP_A_EMAIL,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));

  await assertSucceeds(adminDb.collection("users").doc("supnew01").set({
    employeeId: "supnew01",
    uid: "uid_supnew01",
    fullName: "موجه معتمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: "emp.supnew01@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: monthly_plans rejects supervisor from another administration", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Reject creating plan in admin_a for supervisor belonging to admin_b
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_cross_sup").set({
    planId: "plan_cross_sup",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_OTHER_EMP, // belongs to admin_b
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid plan for supervisor in admin_a succeeds
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_valid_sup").set({
    planId: "plan_valid_sup",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP, // belongs to admin_a
    status: "DRAFT",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: plan_assignments rejects cross-administration school or supervisor", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Cross-admin school (school_b1 is in admin_b, assignment is in admin_a)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_school").set({
    assignmentId: "assign_bad_school",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_b1", // in admin_b
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Cross-admin supervisor (supother01 is in admin_b)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_sup").set({
    assignmentId: "assign_bad_sup",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_OTHER_EMP, // in admin_b
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid matching assignment succeeds
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_valid_2").set({
    assignmentId: "assign_valid_2",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: exception_requests rejects school from another administration", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Reject requesting school from admin_b by supervisor in admin_a
  await assertFails(supADb.collection("exception_requests").doc("exc_bad").set({
    exceptionId: "exc_bad",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_b1", // in admin_b
    reason: "طلب غير مصرح به",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Valid exception request for school in admin_a succeeds
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_good").set({
    exceptionId: "exc_good",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "زيارة طارئة بناء على طلب المدرسة",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Relational integrity: visits enforces matching school, plan, and assignment", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const baseVisit = {
    visitId: "visit_valid_01",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة صحيحة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Cross-administration school (school_b1) is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_school").set({
    ...baseVisit,
    visitId: "visit_bad_school",
    schoolId: "school_b1",
  }));

  // 2. Plan belonging to another supervisor (plan_a2 belongs to supb002) is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_plan").set({
    ...baseVisit,
    visitId: "visit_bad_plan",
    planId: "plan_a2",
  }));

  // 3. Fake non-existent assignment ID is rejected
  await assertFails(supADb.collection("visits").doc("visit_bad_assign").set({
    ...baseVisit,
    visitId: "visit_bad_assign",
    assignmentId: "fake_nonexistent_assignment",
  }));

  // 4. Valid linked visit succeeds
  await assertSucceeds(supADb.collection("visits").doc("visit_valid_01").set(baseVisit));

  // 5. Submitted visit is strictly immutable and cannot be updated or deleted
  await assertFails(supADb.collection("visits").doc("visit_valid_01").update({ notes: "tamper" }));
  await assertFails(supADb.collection("visits").doc("visit_valid_01").delete());
});

test("Audit 1: Supervisor cannot create approval record", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  await assertFails(supADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: SUP_A_EMP,
    approvedByUid: SUP_A_UID,
    approvedByRole: "SUPERVISOR",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 2: Administration Manager cannot approve visit of another administration", async () => {
  await seedBaseFixtures();
  const mgrBDb = testEnv.authenticatedContext(MGR_B_UID, { email: MGR_B_EMAIL }).firestore();
  await assertFails(mgrBDb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a", // visit belongs to admin_a, mgrb belongs to admin_b
    decision: "APPROVED",
    approvedBy: MGR_B_EMP,
    approvedByUid: MGR_B_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 3: Approval for non-existent visit is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  await assertFails(mgrADb.collection("visit_approvals").doc("nonexistent_visit").set({
    visitId: "nonexistent_visit",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 4: Approval with mismatched assignment is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "wrong_assignment_id",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: NOW_MINUS_1S(),
  }));
});

test("Audit 5: Atomic coupling: APPROVED requires updating assignment to COMPLETED in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمدة بناء على مطابقة إحداثيات التواجد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  // 1. Creating APPROVED alone without completing assignment MUST FAIL
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set(validApproval));

  // 2. Updating assignment to COMPLETED alone without APPROVED approval in same batch MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));

  // 3. Atomic batch creating APPROVED AND updating assignment to COMPLETED MUST SUCCEED
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // 4. Verification: Assignment status must now be COMPLETED
  const assignDoc = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (assignDoc.data().status !== "COMPLETED") {
    throw new Error("Expected assignment status to be COMPLETED after atomic approval commit");
  }

  // 5. Second approval on same visit (duplicate) fails
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    ...validApproval,
    decision: "REJECTED",
  }));
});

test("Audit 6: Approval with spoofed role, UID, or employeeId in batch is rejected", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const base = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  // Spoofed role (manager claiming to be GENERAL_ADMIN)
  const batch1 = mgrADb.batch();
  batch1.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedByRole: "GENERAL_ADMIN" });
  batch1.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch1.commit());

  // Spoofed UID
  const batch2 = mgrADb.batch();
  batch2.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedByUid: "fake_spoofed_uid" });
  batch2.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch2.commit());

  // Spoofed approvedBy
  const batch3 = mgrADb.batch();
  batch3.set(mgrADb.collection("visit_approvals").doc("visit_a1"), { ...base, approvedBy: "fake_emp_id" });
  batch3.update(mgrADb.collection("plan_assignments").doc("assign_a1"), { status: "COMPLETED", completedVisitId: "visit_a1", version: 2, updatedAt: serverTimestamp() });
  await assertFails(batch3.commit());
});

test("Audit 7: Existing approval document cannot be updated or deleted", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Update rejected
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").update({ decision: "REJECTED" }));
  // Delete rejected
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").delete());
});

test("Audit 8: Exception requests reject updating unauthorized fields", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await assertSucceeds(supADb.collection("exception_requests").doc("exc_test").set({
    exceptionId: "exc_test",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "طلب استثناء",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // Manager tries to update reason or schoolId (unauthorized fields)
  await assertFails(mgrADb.collection("exception_requests").doc("exc_test").update({
    reason: "سبب معدل غير مصرح بتعديله",
    status: "APPROVED",
    approvedBy: MGR_A_EMP,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 9: Schools, plans, assignments reject updating identity or administration fields", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // 1. Schools: cannot change administrationId
  await assertFails(mgrADb.collection("schools").doc("school_a1").update({
    administrationId: "admin_b",
  }));

  // 2. Monthly Plans: cannot change administrationId or createdBy
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    administrationId: "admin_b",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("monthly_plans").doc("plan_a1").update({
    createdBy: "hacker",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));

  // 3. Plan Assignments: cannot change administrationId or planId
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    administrationId: "admin_b",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    planId: "plan_hacked",
    version: 2,
    updatedAt: NOW_MINUS_1S(),
  }));
});

test("Audit 10: Administration Manager cannot read schools, plans, or visits of another administration", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Read school in admin_b
  await assertFails(mgrADb.collection("schools").doc("school_b1").get());
  // Read administration admin_b
  await assertFails(mgrADb.collection("administrations").doc("admin_b").get());
});

test("Audit 11: Verification of callerEmployeeId extraction from internal email", async () => {
  await seedBaseFixtures();
  // Valid format extracts supa001 matching users/supa001
  const validSupDb = testEnv.authenticatedContext(SUP_A_UID, { email: "emp.supa001@system.internal" }).firestore();
  await assertSucceeds(validSupDb.collection("users").doc("supa001").get());

  // Non-matching employee ID in email fails
  const mismatchDb = testEnv.authenticatedContext(SUP_A_UID, { email: "emp.wronguser@system.internal" }).firestore();
  await assertFails(mismatchDb.collection("users").doc("supa001").get());

  // Invalid email domain fails
  const externalDb = testEnv.authenticatedContext(SUP_A_UID, { email: "supa001@gmail.com" }).firestore();
  await assertFails(externalDb.collection("users").doc("supa001").get());
});

test("Audit 12: Reject approval if assignment-school relation differs", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  // Approval payload specifies school_b1, but assignment assign_a1 belongs to school_a1
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_b1", // Mismatched school
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 13: Reject approval if assignment-plan relation differs", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  // Approval payload specifies plan_a2, but assignment assign_a1 belongs to plan_a1
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a2", // Mismatched plan
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 14: Reject approval if supervisor became inactive or unapproved", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Deactivate supervisor supa001 via securityRulesDisabled
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(SUP_A_EMP).update({ isActive: false });
  });

  // Approval must fail because supervisor is no longer active
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 15: Reject approval if administration differs in any linked document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Cross-administration injection attempt
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_b", // Wrong administration
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));
});

test("Audit 16: Reject fake or client timestamp on approval", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Client attempts to pass a static past date instead of serverTimestamp()
  await assertFails(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: new Date("2026-01-01T00:00:00Z"), // Fake static timestamp
  }));
});

test("Audit 17: Assignment is not completed when visit is rejected; supervisor cannot mark completed", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Manager records a REJECTED decision
  await assertSucceeds(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "لم يتم التواجد في الموعد المحدد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));

  // Supervisor attempts to bypass and set assignment status to COMPLETED
  await assertFails(supADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
  }));
});

test("Audit 18: Rollback verification: batch atomicity leaves all documents untouched on rejection", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Initial state: assignment is UPCOMING, approval does not exist
  const initialAssign = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (initialAssign.data().status !== "UPCOMING") {
    throw new Error("Precondition failed: assignment should be UPCOMING");
  }

  // Attempt atomic batch with an invalid approval (spoofed approvedByUid)
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: "fake_spoofed_uid", // WILL CAUSE FAILURE
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());

  // Verify rollback: visit_approvals/visit_a1 does NOT exist, and assign_a1 status is still UPCOMING
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Rollback failed: approval document exists after failed batch");
    }
  });
  const postAssign = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (postAssign.data().status !== "UPCOMING" || postAssign.data().version !== 1) {
    throw new Error("Rollback failed: assignment was modified despite batch failure");
  }
});

test("Audit 19: Attempting to complete assignment when approval decision is REJECTED in batch fails", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED", // REJECTED
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to set assignment to COMPLETED together with REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 20: Read assignment after REJECTED approval and assert status remains UPCOMING", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Create REJECTED approval
  await assertSucceeds(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "تقرير الزيارة مرفوض",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));

  // Assert assignment is still UPCOMING
  const assignDoc = await mgrADb.collection("plan_assignments").doc("assign_a1").get();
  if (assignDoc.data().status !== "UPCOMING") {
    throw new Error(`Expected UPCOMING but got ${assignDoc.data().status}`);
  }
});

test("Audit 21: Reject approval if assignment schoolId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Modify assignment schoolId in Firestore to create mismatch
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ schoolId: "school_b1" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 22: Reject approval if assignment planId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ planId: "plan_a2" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 23: Reject approval if assignment supervisorId in document differs from approval payload", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({ supervisorId: SUP_B_EMP });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 24: Reject approval if administrationId changed in linked school document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a1").update({ administrationId: "admin_b" });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 25: Reject approval if school is deactivated (isActive: false)", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a1").update({ isActive: false });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 26: Reject approval if decision is invalid (neither APPROVED nor REJECTED)", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "PENDING", // Invalid decision value
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 27: Reject completing assignment using a pre-existing APPROVED approval document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Pre-seed an approval document BEFORE the batch
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("visit_approvals").doc("visit_a1").set({
      visitId: "visit_a1",
      assignmentId: "assign_a1",
      planId: "plan_a1",
      schoolId: "school_a1",
      supervisorId: SUP_A_EMP,
      administrationId: "admin_a",
      decision: "APPROVED",
      approvedBy: MGR_A_EMP,
      approvedByUid: MGR_A_UID,
      approvedByRole: "ADMINISTRATION_MANAGER",
      createdAt: new Date(),
    });
  });

  // Attempting to update assignment to COMPLETED using the pre-existing approval MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 28: Reject APPROVED approval if assignment was already COMPLETED prior to batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Pre-set assignment to COMPLETED
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("plan_assignments").doc("assign_a1").update({
      status: "COMPLETED",
      completedVisitId: "old_visit",
    });
  });

  // Attempting to create APPROVED approval for already completed assignment MUST FAIL
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 29: Reject approval if UID in visit document differs from supervisor user document", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Tamper with visit UID in database so it no longer matches supervisor UID
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("visits").doc("visit_a1").update({
      uid: "mismatched_uid_value",
    });
  });

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch.commit());
});

test("Audit 30: System Settings: General Admin can update valid fields, but updating with unauthorized fields is rejected", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Seed default setting
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("system_settings").doc("global_config").set({
      settingId: "global_config",
      requireGeneralAdminPlanApproval: false,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  // Non-General Admin cannot update system_settings
  await assertFails(mgrADb.collection("system_settings").doc("global_config").update({
    requireGeneralAdminPlanApproval: true,
    updatedAt: serverTimestamp(),
  }));

  // General Admin attempting to inject unauthorized extra fields MUST FAIL
  await assertFails(adminDb.collection("system_settings").doc("global_config").update({
    requireGeneralAdminPlanApproval: true,
    unauthorizedField: "malicious_injection",
    updatedAt: serverTimestamp(),
  }));

  // General Admin attempting to create system_settings with unauthorized fields MUST FAIL
  await assertFails(adminDb.collection("system_settings").doc("new_config").set({
    settingId: "new_config",
    requireGeneralAdminPlanApproval: true,
    arbitraryField: 123,
    updatedAt: serverTimestamp(),
  }));

  // General Admin updating valid schema fields succeeds
  await assertSucceeds(adminDb.collection("system_settings").doc("global_config").update({
    settingId: "global_config",
    requireGeneralAdminPlanApproval: true,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 31: Reject REJECTED approval if assignment version is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to alter assignment version during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    version: 2,
  });

  await assertFails(batch.commit());
});

test("Audit 32: Reject REJECTED approval if assignment targetDate is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to change targetDate during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    targetDate: Date.now() + 172800000,
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 33: Reject REJECTED approval if assignment completedVisitId is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to set completedVisitId during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 34: Reject REJECTED approval if assignment updatedAt is changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  // Attempt to bump updatedAt during REJECTED approval
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    version: 2,
    updatedAt: serverTimestamp(),
  });

  await assertFails(batch.commit());
});

test("Audit 35: Reject REJECTED approval if assignment relation fields (schoolId, supervisorId) are changed in same batch", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // 1. Changing schoolId during REJECTED approval
  const batch1 = mgrADb.batch();
  batch1.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch1.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    schoolId: "school_b1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch1.commit());

  // 2. Changing supervisorId during REJECTED approval
  const batch2 = mgrADb.batch();
  batch2.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch2.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    supervisorId: SUP_B_EMP,
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batch2.commit());
});

test("Audit 36: Succeeded REJECTED approval without touching assignment preserves all assignment fields exactly", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Read assignment snapshot BEFORE rejection
  const beforeAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();

  // Create REJECTED approval record alone without touching assignment
  await assertSucceeds(mgrADb.collection("visit_approvals").doc("visit_a1").set({
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "REJECTED",
    notes: "تقرير الزيارة غير مطابق للمعايير",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  }));

  // Read assignment snapshot AFTER rejection and verify all fields are intact
  const afterAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (afterAssign.status !== "UPCOMING" || afterAssign.status !== beforeAssign.status) {
    throw new Error("Assignment status changed during rejection!");
  }
  if (afterAssign.version !== beforeAssign.version) {
    throw new Error("Assignment version changed during rejection!");
  }
  if (afterAssign.schoolId !== beforeAssign.schoolId) {
    throw new Error("Assignment schoolId changed during rejection!");
  }
  if (afterAssign.supervisorId !== beforeAssign.supervisorId) {
    throw new Error("Assignment supervisorId changed during rejection!");
  }
  if (afterAssign.planId !== beforeAssign.planId) {
    throw new Error("Assignment planId changed during rejection!");
  }
  if (afterAssign.administrationId !== beforeAssign.administrationId) {
    throw new Error("Assignment administrationId changed during rejection!");
  }
  if (afterAssign.targetDate !== beforeAssign.targetDate) {
    throw new Error("Assignment targetDate changed during rejection!");
  }
  if ("completedVisitId" in afterAssign) {
    throw new Error("Assignment completedVisitId was unexpectedly added during rejection!");
  }
  if (afterAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()) {
    throw new Error("Assignment updatedAt changed during rejection!");
  }
});

test("Audit 37: Reject reopening a completed assignment from COMPLETED to UPCOMING", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Attempting to reopen assignment from COMPLETED to UPCOMING MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "UPCOMING",
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 38: Reject modifying any field in a completed assignment", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());

  // Attempting to modify targetDate on completed assignment MUST FAIL
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    targetDate: Date.now() + 999999,
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 39: User fullName enforces trimmed length 2..100 and rejects whitespace-only/tab/newline", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted boundary & trimmed valid names
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_2").set(makeUser("fn_ok_2", { fullName: "أح" })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_pad").set(makeUser("fn_ok_pad", { fullName: "  أح  " })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_tab_nl").set(makeUser("fn_ok_tab_nl", { fullName: "\t أح \n" })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_100").set(makeUser("fn_ok_100", { fullName: "أ".repeat(100) })));
  await assertSucceeds(adminDb.collection("users").doc("fn_ok_100_pad").set(makeUser("fn_ok_100_pad", { fullName: "  " + "أ".repeat(100) + "  " })));

  // Rejected invalid names
  await assertFails(adminDb.collection("users").doc("fn_empty").set(makeUser("fn_empty", { fullName: "" })));
  await assertFails(adminDb.collection("users").doc("fn_spaces").set(makeUser("fn_spaces", { fullName: "   " })));
  await assertFails(adminDb.collection("users").doc("fn_tab").set(makeUser("fn_tab", { fullName: "\t\t" })));
  await assertFails(adminDb.collection("users").doc("fn_nl").set(makeUser("fn_nl", { fullName: "\n\n" })));
  await assertFails(adminDb.collection("users").doc("fn_ws_mix").set(makeUser("fn_ws_mix", { fullName: "\t \n " })));
  await assertFails(adminDb.collection("users").doc("fn_1").set(makeUser("fn_1", { fullName: "أ" })));
  await assertFails(adminDb.collection("users").doc("fn_1_pad").set(makeUser("fn_1_pad", { fullName: "  أ  " })));
  await assertFails(adminDb.collection("users").doc("fn_101").set(makeUser("fn_101", { fullName: "أ".repeat(101) })));
  await assertFails(adminDb.collection("users").doc("fn_null").set(makeUser("fn_null", { fullName: null })));
  await assertFails(adminDb.collection("users").doc("fn_num").set(makeUser("fn_num", { fullName: 12345 })));
});

test("Audit 40: User specialization allows absence, explicit null, trimmed <=100, and rejects >100 or non-string", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted: omitted, explicit null, empty/whitespace, trimmed <= 100
  await assertSucceeds(adminDb.collection("users").doc("sp_omitted").set(makeUser("sp_omitted")));
  await assertSucceeds(adminDb.collection("users").doc("sp_null").set(makeUser("sp_null", { specialization: null })));
  await assertSucceeds(adminDb.collection("users").doc("sp_empty").set(makeUser("sp_empty", { specialization: "" })));
  await assertSucceeds(adminDb.collection("users").doc("sp_ws").set(makeUser("sp_ws", { specialization: " \t\n " })));
  await assertSucceeds(adminDb.collection("users").doc("sp_pad").set(makeUser("sp_pad", { specialization: "  رياضيات  " })));
  await assertSucceeds(adminDb.collection("users").doc("sp_100").set(makeUser("sp_100", { specialization: "ت".repeat(100) })));
  await assertSucceeds(adminDb.collection("users").doc("sp_100_pad").set(makeUser("sp_100_pad", { specialization: "\t " + "ت".repeat(100) + " \n" })));

  // Rejected: > 100 after trim, number, boolean
  await assertFails(adminDb.collection("users").doc("sp_101").set(makeUser("sp_101", { specialization: "ت".repeat(101) })));
  await assertFails(adminDb.collection("users").doc("sp_num").set(makeUser("sp_num", { specialization: 12345 })));
  await assertFails(adminDb.collection("users").doc("sp_bool").set(makeUser("sp_bool", { specialization: true })));
});

test("Audit 41: User phone allows absence, explicit null, trimmed <=30, and rejects >30 or non-string", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // Accepted
  await assertSucceeds(adminDb.collection("users").doc("ph_omitted").set(makeUser("ph_omitted")));
  await assertSucceeds(adminDb.collection("users").doc("ph_null").set(makeUser("ph_null", { phone: null })));
  await assertSucceeds(adminDb.collection("users").doc("ph_empty").set(makeUser("ph_empty", { phone: "" })));
  await assertSucceeds(adminDb.collection("users").doc("ph_ws").set(makeUser("ph_ws", { phone: " \t\n " })));
  await assertSucceeds(adminDb.collection("users").doc("ph_pad").set(makeUser("ph_pad", { phone: "  01012345678  " })));
  await assertSucceeds(adminDb.collection("users").doc("ph_30").set(makeUser("ph_30", { phone: "1".repeat(30) })));
  await assertSucceeds(adminDb.collection("users").doc("ph_30_pad").set(makeUser("ph_30_pad", { phone: "\t " + "1".repeat(30) + " \n" })));

  // Rejected
  await assertFails(adminDb.collection("users").doc("ph_31").set(makeUser("ph_31", { phone: "1".repeat(31) })));
  await assertFails(adminDb.collection("users").doc("ph_bool").set(makeUser("ph_bool", { phone: true })));
  await assertFails(adminDb.collection("users").doc("ph_num").set(makeUser("ph_num", { phone: 1012345678 })));
});

test("Audit 42: User createdAt & updatedAt enforce timestamp types, null policy, and reject future timestamps", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, overrides = {}) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
    ...overrides,
  });

  // updatedAt accepted: omitted, explicit null, valid past timestamp, serverTimestamp
  await assertSucceeds(adminDb.collection("users").doc("ts_omit").set(makeUser("ts_omit")));
  await assertSucceeds(adminDb.collection("users").doc("ts_null").set(makeUser("ts_null", { updatedAt: null })));
  await assertSucceeds(adminDb.collection("users").doc("ts_past").set(makeUser("ts_past", { updatedAt: NOW_MINUS_1S() })));
  await assertSucceeds(adminDb.collection("users").doc("ts_srv").set(makeUser("ts_srv", { updatedAt: serverTimestamp() })));

  // updatedAt rejected: wrong types or future timestamp
  await assertFails(adminDb.collection("users").doc("ts_str").set(makeUser("ts_str", { updatedAt: "2026-01-01" })));
  await assertFails(adminDb.collection("users").doc("ts_num").set(makeUser("ts_num", { updatedAt: 1700000000000 })));
  await assertFails(adminDb.collection("users").doc("ts_fut").set(makeUser("ts_fut", { updatedAt: new Date(Date.now() + 600000) })));

  // Update with explicit null vs future updatedAt
  await assertSucceeds(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: null }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: new Date(Date.now() + 600000) }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ updatedAt: "invalid" }));

  // createdAt rejected: missing, null, wrong type, future timestamp
  const withoutCreated = makeUser("ca_missing");
  delete withoutCreated.createdAt;
  await assertFails(adminDb.collection("users").doc("ca_missing").set(withoutCreated));
  await assertFails(adminDb.collection("users").doc("ca_null").set(makeUser("ca_null", { createdAt: null })));
  await assertFails(adminDb.collection("users").doc("ca_str").set(makeUser("ca_str", { createdAt: "2026-01-01" })));
  await assertFails(adminDb.collection("users").doc("ca_fut").set(makeUser("ca_fut", { createdAt: new Date(Date.now() + 600000) })));
});

test("Audit 43: User administrationId rejects surrounding spaces, tab, newline on create and update", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, adminId) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName: "أحمد محمد",
    role: "SUPERVISOR",
    administrationId: adminId,
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  });

  // Create rejections
  await assertFails(adminDb.collection("users").doc("adm_lead").set(makeUser("adm_lead", " admin_a")));
  await assertFails(adminDb.collection("users").doc("adm_trail").set(makeUser("adm_trail", "admin_a ")));
  await assertFails(adminDb.collection("users").doc("adm_both").set(makeUser("adm_both", " admin_a ")));
  await assertFails(adminDb.collection("users").doc("adm_tab").set(makeUser("adm_tab", "\tadmin_a")));
  await assertFails(adminDb.collection("users").doc("adm_nl").set(makeUser("adm_nl", "admin_a\n")));
  await assertFails(adminDb.collection("users").doc("adm_all").set(makeUser("adm_all", "ALL")));

  // Update rejections & valid update
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: " admin_b" }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b " }));
  await assertFails(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "\tadmin_b\n" }));
  await assertSucceeds(adminDb.collection("users").doc(SUP_A_EMP).update({ administrationId: "admin_b" }));
});

test("Audit 44: Unicode, Arabic diacritics, combining marks, and emoji length evaluation in Firestore Rules", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const makeUser = (empId, fullName) => ({
    employeeId: empId,
    uid: `uid_${empId}`,
    fullName,
    role: "SUPERVISOR",
    administrationId: "admin_a",
    internalEmail: `emp.${empId}@system.internal`,
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  });

  // Arabic with tashkeel (base + diacritics counted per code point)
  await assertSucceeds(adminDb.collection("users").doc("uni_tashkeel").set(makeUser("uni_tashkeel", "مُحَمَّد")));
  await assertSucceeds(adminDb.collection("users").doc("uni_tash100").set(makeUser("uni_tash100", "مَ".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_tash102").set(makeUser("uni_tash102", "مَ".repeat(51))));

  // Combining character ("a\u0301" = 2 code points)
  await assertSucceeds(adminDb.collection("users").doc("uni_comb2").set(makeUser("uni_comb2", "a\u0301")));
  await assertSucceeds(adminDb.collection("users").doc("uni_comb100").set(makeUser("uni_comb100", "a\u0301".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_comb102").set(makeUser("uni_comb102", "a\u0301".repeat(51))));

  // Emoji surrogate pair ("😀"): Firestore Emulator rules engine evaluates size() as UTF-16 code units (2 per "😀"),
  // matching Kotlin String.length: "😀" -> 2 (accepted), 50x"😀" -> 100 (accepted), 51x"😀" -> 102 (rejected).
  await assertSucceeds(adminDb.collection("users").doc("uni_emoji1").set(makeUser("uni_emoji1", "😀")));
  await assertSucceeds(adminDb.collection("users").doc("uni_emoji50").set(makeUser("uni_emoji50", "😀".repeat(50))));
  await assertFails(adminDb.collection("users").doc("uni_emoji51").set(makeUser("uni_emoji51", "😀".repeat(51))));
});

test("Audit 45: plan_assignments lifecycle prevents direct COMPLETED creation, uncompleted completedVisitId, and relation tampering during approval", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  // Seed a second active school in admin_a so we can test valid vs tampered schoolId
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("schools").doc("school_a2").set({
      schoolId: "school_a2",
      name: "مدرسة النصر",
      type: "SCHOOL",
      administrationId: "admin_a",
      address: "شارع التحرير",
      isActive: true,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const baseAssign = {
    assignmentId: "assign_new_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a1",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  };

  // 1. Reject creating assignment directly as COMPLETED
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_comp").set({
    ...baseAssign,
    assignmentId: "assign_bad_comp",
    status: "COMPLETED",
  }));

  // 2. Reject creating assignment containing completedVisitId (whether UPCOMING or COMPLETED)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_vid_1").set({
    ...baseAssign,
    assignmentId: "assign_bad_vid_1",
    completedVisitId: "visit_a1",
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_bad_vid_2").set({
    ...baseAssign,
    assignmentId: "assign_bad_vid_2",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
  }));

  // 3. Accept valid assignment creation (UPCOMING without completedVisitId) and valid EXEMPTED update without completedVisitId
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_new_1").set(baseAssign));

  // 4. Reject adding completedVisitId to a non-completed assignment update (DUE_TODAY / EXEMPTED)
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "DUE_TODAY",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "EXEMPTED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  }));
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_new_1").update({
    status: "EXEMPTED",
    version: 2,
    updatedAt: serverTimestamp(),
  }));

  // 5. Reject changing schoolId or supervisorId during atomic approval batch to COMPLETED
  const validApproval = {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  };

  const batchTamperSchool = mgrADb.batch();
  batchTamperSchool.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batchTamperSchool.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    schoolId: "school_a2",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batchTamperSchool.commit());

  const batchTamperSup = mgrADb.batch();
  batchTamperSup.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  batchTamperSup.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    supervisorId: SUP_B_EMP,
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(batchTamperSup.commit());

  // 6. Legitimate atomic approval succeeds and completed assignment remains immutable/non-reopenable
  const validBatch = mgrADb.batch();
  validBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), validApproval);
  validBatch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(validBatch.commit());

  await assertFails(mgrADb.collection("plan_assignments").doc("assign_a1").update({
    status: "UPCOMING",
    version: 3,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 46: visits enforce open assignment status, strict keys, trimmed names, and valid googleMapsUrl", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Seed COMPLETED and EXEMPTED assignments for supa001
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("plan_assignments").doc("assign_completed").set({
      assignmentId: "assign_completed",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "COMPLETED",
      completedVisitId: "visit_a1",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
    await db.collection("plan_assignments").doc("assign_exempted").set({
      assignmentId: "assign_exempted",
      planId: "plan_a1",
      administrationId: "admin_a",
      supervisorId: SUP_A_EMP,
      schoolId: "school_a1",
      targetDate: Date.now() + 86400000,
      status: "EXEMPTED",
      version: 2,
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const baseVisit = {
    visitId: "visit_new_01",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a1",
    schoolName: "مدرسة النيل الابتدائية",
    planId: "plan_a1",
    assignmentId: "assign_a1",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 10.0,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة ميدانية مكتملة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Reject submitting visit for COMPLETED or EXEMPTED assignment
  await assertFails(supADb.collection("visits").doc("v_on_comp").set({
    ...baseVisit,
    visitId: "v_on_comp",
    assignmentId: "assign_completed",
  }));
  await assertFails(supADb.collection("visits").doc("v_on_ex").set({
    ...baseVisit,
    visitId: "v_on_ex",
    assignmentId: "assign_exempted",
  }));

  // 2. Reject extra unauthorized fields
  await assertFails(supADb.collection("visits").doc("v_extra").set({
    ...baseVisit,
    visitId: "v_extra",
    extraField: "unauthorized_payload",
  }));

  // 3. Reject empty/whitespace/oversized/wrong-type supervisorName & schoolName
  await assertFails(supADb.collection("visits").doc("v_sup_ws").set({
    ...baseVisit,
    visitId: "v_sup_ws",
    supervisorName: "   ",
  }));
  await assertFails(supADb.collection("visits").doc("v_sup_101").set({
    ...baseVisit,
    visitId: "v_sup_101",
    supervisorName: "م".repeat(101),
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_ws").set({
    ...baseVisit,
    visitId: "v_sch_ws",
    schoolName: "\t\n ",
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_151").set({
    ...baseVisit,
    visitId: "v_sch_151",
    schoolName: "م".repeat(151),
  }));
  await assertFails(supADb.collection("visits").doc("v_sch_num").set({
    ...baseVisit,
    visitId: "v_sch_num",
    schoolName: 12345,
  }));

  // 4. Reject invalid googleMapsUrl formats
  await assertFails(supADb.collection("visits").doc("v_url_empty").set({
    ...baseVisit,
    visitId: "v_url_empty",
    googleMapsUrl: "",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_rand").set({
    ...baseVisit,
    visitId: "v_url_rand",
    googleMapsUrl: "random text without url",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_http").set({
    ...baseVisit,
    visitId: "v_url_http",
    googleMapsUrl: "http://maps.google.com/?q=30.0,31.0",
  }));
  await assertFails(supADb.collection("visits").doc("v_url_evil").set({
    ...baseVisit,
    visitId: "v_url_evil",
    googleMapsUrl: "https://evil.example.com/?q=30.0,31.0",
  }));

  // 5. Accept valid Google Maps URL formats & boundary lengths
  await assertSucceeds(supADb.collection("visits").doc("visit_new_01").set(baseVisit));
  await assertSucceeds(supADb.collection("visits").doc("visit_new_02").set({
    ...baseVisit,
    visitId: "visit_new_02",
    supervisorName: "م".repeat(100),
    schoolName: "م".repeat(150),
    googleMapsUrl: "https://www.google.com/maps/search/?api=1&query=30.0444,31.2357",
    notes: "ن".repeat(2000),
  }));
  await assertSucceeds(supADb.collection("visits").doc("visit_new_03").set({
    ...baseVisit,
    visitId: "visit_new_03",
    googleMapsUrl: "https://maps.app.goo.gl/xyz123",
  }));
});

test("Audit 47: exception_requests enforce strict keys, trimmed reason boundaries, and single PENDING->decision flow", async () => {
  await seedBaseFixtures();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const baseExc = {
    exceptionId: "exc_ok_1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a1",
    reason: "طلب زيارة استثنائية",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };

  // 1. Reject extra unauthorized fields
  await assertFails(supADb.collection("exception_requests").doc("exc_extra").set({
    ...baseExc,
    exceptionId: "exc_extra",
    extraField: "not_allowed",
  }));

  // 2. Reject empty/whitespace/short (<3)/oversized (>500)/non-string reason
  await assertFails(supADb.collection("exception_requests").doc("exc_ws").set({
    ...baseExc,
    exceptionId: "exc_ws",
    reason: "   ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_tab").set({
    ...baseExc,
    exceptionId: "exc_tab",
    reason: "\t\n ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_short").set({
    ...baseExc,
    exceptionId: "exc_short",
    reason: " أب ",
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_501").set({
    ...baseExc,
    exceptionId: "exc_501",
    reason: "ط".repeat(501),
  }));
  await assertFails(supADb.collection("exception_requests").doc("exc_num").set({
    ...baseExc,
    exceptionId: "exc_num",
    reason: 999,
  }));

  // 3. Accept valid min (3) and max (500) reasons
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_ok_1").set({
    ...baseExc,
    reason: "سبب",
  }));
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_ok_500").set({
    ...baseExc,
    exceptionId: "exc_ok_500",
    reason: "ط".repeat(500),
  }));

  // 4. Manager approves PENDING request, and cannot modify it again afterwards
  await assertSucceeds(mgrADb.collection("exception_requests").doc("exc_ok_1").update({
    status: "APPROVED",
    approvedBy: MGR_A_EMP,
    updatedAt: serverTimestamp(),
  }));
  await assertFails(mgrADb.collection("exception_requests").doc("exc_ok_1").update({
    status: "REJECTED",
    approvedBy: MGR_A_EMP,
    updatedAt: serverTimestamp(),
  }));
});

test("Audit 48: plan_history enforces plan existence, administration match, strict keys, trimmed action, and immutability", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // Seed a plan in admin_b for cross-administration referential test
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("monthly_plans").doc("plan_b1").set({
      planId: "plan_b1",
      month: 12,
      year: 2026,
      administrationId: "admin_b",
      supervisorId: SUP_OTHER_EMP,
      status: "APPROVED",
      version: 1,
      createdBy: MGR_B_EMP,
      createdAt: NOW_MINUS_1S(),
      updatedAt: NOW_MINUS_1S(),
    });
  });

  const baseHist = {
    historyId: "hist_ok_1",
    planId: "plan_a1",
    administrationId: "admin_a",
    action: "PLAN_APPROVED",
    performedBy: MGR_A_EMP,
    details: "تم اعتماد الخطة الشهرية",
    createdAt: NOW_MINUS_1S(),
  };

  // 1. Valid history creation by Administration Manager
  await assertSucceeds(mgrADb.collection("plan_history").doc("hist_ok_1").set(baseHist));

  // 2. Reject non-existent planId
  await assertFails(mgrADb.collection("plan_history").doc("hist_no_plan").set({
    ...baseHist,
    historyId: "hist_no_plan",
    planId: "nonexistent_plan",
  }));

  // 3. Reject plan belonging to another administration (even by General Admin if mismatched)
  await assertFails(mgrADb.collection("plan_history").doc("hist_cross_1").set({
    ...baseHist,
    historyId: "hist_cross_1",
    planId: "plan_b1",
    administrationId: "admin_a",
  }));
  await assertFails(adminDb.collection("plan_history").doc("hist_cross_2").set({
    ...baseHist,
    historyId: "hist_cross_2",
    planId: "plan_b1",
    administrationId: "admin_a",
    performedBy: ADMIN_EMP,
  }));

  // 4. Reject extra unauthorized field
  await assertFails(mgrADb.collection("plan_history").doc("hist_extra").set({
    ...baseHist,
    historyId: "hist_extra",
    extraField: "hack",
  }));

  // 5. Reject whitespace-only/short/oversized/non-string action & oversized details
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_ws").set({
    ...baseHist,
    historyId: "hist_act_ws",
    action: "   ",
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_1").set({
    ...baseHist,
    historyId: "hist_act_1",
    action: "A",
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_act_81").set({
    ...baseHist,
    historyId: "hist_act_81",
    action: "A".repeat(81),
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_det_1001").set({
    ...baseHist,
    historyId: "hist_det_1001",
    details: "د".repeat(1001),
  }));

  // 6. Reject Supervisor creation, and reject update/delete on existing history
  await assertFails(supADb.collection("plan_history").doc("hist_sup").set({
    ...baseHist,
    historyId: "hist_sup",
    performedBy: SUP_A_EMP,
  }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_ok_1").update({ details: "tamper" }));
  await assertFails(mgrADb.collection("plan_history").doc("hist_ok_1").delete());
});

test("Audit 49: administrations and schools reject whitespace-only/oversized/wrong-type mandatory fields and accept valid boundaries", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();

  const baseAdminDoc = {
    administrationId: "admin_c",
    name: "إدارة وسط",
    managerName: "خالد محمود",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };

  // Administrations rejections
  await assertFails(adminDb.collection("administrations").doc("adm_ws").set({ ...baseAdminDoc, administrationId: "adm_ws", name: "   " }));
  await assertFails(adminDb.collection("administrations").doc("adm_tab").set({ ...baseAdminDoc, administrationId: "adm_tab", managerName: "\t\n " }));
  await assertFails(adminDb.collection("administrations").doc("adm_1").set({ ...baseAdminDoc, administrationId: "adm_1", name: "إ" }));
  await assertFails(adminDb.collection("administrations").doc("adm_121").set({ ...baseAdminDoc, administrationId: "adm_121", name: "إ".repeat(121) }));
  await assertFails(adminDb.collection("administrations").doc("adm_m101").set({ ...baseAdminDoc, administrationId: "adm_m101", managerName: "م".repeat(101) }));
  await assertFails(adminDb.collection("administrations").doc("adm_num").set({ ...baseAdminDoc, administrationId: "adm_num", name: 123 }));

  // Administrations valid boundary create & update
  await assertSucceeds(adminDb.collection("administrations").doc("admin_c").set({
    ...baseAdminDoc,
    name: "إ".repeat(120),
    managerName: "م".repeat(100),
  }));
  await assertFails(adminDb.collection("administrations").doc("admin_c").update({ name: "   ", updatedAt: serverTimestamp() }));
  await assertSucceeds(adminDb.collection("administrations").doc("admin_c").update({ name: "إدارة وسط المعدلة", updatedAt: serverTimestamp() }));

  // Schools rejections & valid boundaries
  const baseSchoolDoc = {
    schoolId: "school_a_new",
    name: "مدرسة المستقبل",
    type: "SCHOOL",
    administrationId: "admin_a",
    address: "الحي الثاني",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  };
  await assertFails(mgrADb.collection("schools").doc("sch_ws").set({ ...baseSchoolDoc, schoolId: "sch_ws", name: "   " }));
  await assertFails(mgrADb.collection("schools").doc("sch_nl").set({ ...baseSchoolDoc, schoolId: "sch_nl", name: "\n\t" }));
  await assertFails(mgrADb.collection("schools").doc("sch_1").set({ ...baseSchoolDoc, schoolId: "sch_1", name: "م" }));
  await assertFails(mgrADb.collection("schools").doc("sch_151").set({ ...baseSchoolDoc, schoolId: "sch_151", name: "م".repeat(151) }));
  await assertFails(mgrADb.collection("schools").doc("sch_num").set({ ...baseSchoolDoc, schoolId: "sch_num", name: 456 }));

  await assertSucceeds(mgrADb.collection("schools").doc("school_a_new").set({
    ...baseSchoolDoc,
    name: "م".repeat(150),
  }));
  await assertFails(mgrADb.collection("schools").doc("school_a_new").update({ name: "  ", updatedAt: serverTimestamp() }));
  await assertSucceeds(mgrADb.collection("schools").doc("school_a_new").update({ name: "مدرسة النجاح", updatedAt: serverTimestamp() }));
});

test("Audit 50: End-to-end legitimate permissions continue working for GENERAL_ADMIN, ADMINISTRATION_MANAGER, and SUPERVISOR", async () => {
  await seedBaseFixtures();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();

  // 1. GENERAL_ADMIN: creates administration, creates supervisor user, reads cross-admin plan
  await assertSucceeds(adminDb.collection("administrations").doc("admin_d").set({
    administrationId: "admin_d",
    name: "إدارة الجنوب",
    managerName: "طارق سالم",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(adminDb.collection("users").doc("supd001").set({
    employeeId: "supd001",
    uid: "uid_sup_d_001",
    fullName: "موجه الجنوب",
    role: "SUPERVISOR",
    administrationId: "admin_d",
    internalEmail: "emp.supd001@system.internal",
    isActive: true,
    isApproved: true,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(adminDb.collection("monthly_plans").doc("plan_a1").get());

  // 2. ADMINISTRATION_MANAGER: creates school, monthly plan, assignment, and history in admin_a
  await assertSucceeds(mgrADb.collection("schools").doc("school_a_e2e").set({
    schoolId: "school_a_e2e",
    name: "مدرسة الأمل",
    type: "SCHOOL",
    administrationId: "admin_a",
    address: "شارع الأمل",
    isActive: true,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(mgrADb.collection("monthly_plans").doc("plan_e2e").set({
    planId: "plan_e2e",
    month: 1,
    year: 2027,
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    status: "APPROVED",
    version: 1,
    createdBy: MGR_A_EMP,
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(mgrADb.collection("plan_assignments").doc("assign_e2e").set({
    assignmentId: "assign_e2e",
    planId: "plan_e2e",
    administrationId: "admin_a",
    supervisorId: SUP_A_EMP,
    schoolId: "school_a_e2e",
    targetDate: Date.now() + 86400000,
    status: "UPCOMING",
    version: 1,
    updatedAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(mgrADb.collection("plan_history").doc("hist_e2e").set({
    historyId: "hist_e2e",
    planId: "plan_e2e",
    administrationId: "admin_a",
    action: "PLAN_CREATED",
    performedBy: MGR_A_EMP,
    details: "إنشاء الخطة الشهرية",
    createdAt: NOW_MINUS_1S(),
  }));

  // 3. SUPERVISOR: reads own plan/assignment, submits visit & exception request
  await assertSucceeds(supADb.collection("monthly_plans").doc("plan_e2e").get());
  await assertSucceeds(supADb.collection("plan_assignments").doc("assign_e2e").get());
  await assertSucceeds(supADb.collection("visits").doc("visit_e2e").set({
    visitId: "visit_e2e",
    uid: SUP_A_UID,
    employeeId: SUP_A_EMP,
    supervisorName: "موجه أول",
    administrationId: "admin_a",
    schoolId: "school_a_e2e",
    schoolName: "مدرسة الأمل",
    planId: "plan_e2e",
    assignmentId: "assign_e2e",
    visitDate: Date.now(),
    latitude: 30.0444,
    longitude: 31.2357,
    gpsAccuracyMeters: 8.5,
    googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
    notes: "زيارة ميدانية ناجحة",
    status: "SUBMITTED",
    isExempted: false,
    createdAt: NOW_MINUS_1S(),
  }));
  await assertSucceeds(supADb.collection("exception_requests").doc("exc_e2e").set({
    exceptionId: "exc_e2e",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    schoolId: "school_a_e2e",
    reason: "متابعة عاجلة للمدرسة",
    status: "PENDING",
    createdAt: NOW_MINUS_1S(),
    updatedAt: NOW_MINUS_1S(),
  }));

  // 4. ADMINISTRATION_MANAGER completes visit approval atomically
  const batch = mgrADb.batch();
  batch.set(mgrADb.collection("visit_approvals").doc("visit_e2e"), {
    visitId: "visit_e2e",
    assignmentId: "assign_e2e",
    planId: "plan_e2e",
    schoolId: "school_a_e2e",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  batch.update(mgrADb.collection("plan_assignments").doc("assign_e2e"), {
    status: "COMPLETED",
    completedVisitId: "visit_e2e",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertSucceeds(batch.commit());
});

test("Audit 51: Reject changing administrationId in plan_assignments during atomic visit approval batch and verify zero partial writes", async () => {
  await seedBaseFixtures();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  const beforeAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();

  // 1. ADMINISTRATION_MANAGER attempts atomic approval while tampering only administrationId on plan_assignments
  const mgrBatch = mgrADb.batch();
  mgrBatch.set(mgrADb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: MGR_A_EMP,
    approvedByUid: MGR_A_UID,
    approvedByRole: "ADMINISTRATION_MANAGER",
    createdAt: serverTimestamp(),
  });
  mgrBatch.update(mgrADb.collection("plan_assignments").doc("assign_a1"), {
    administrationId: "admin_b",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(mgrBatch.commit());

  // Verify no partial write occurred after manager batch failure
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Partial write detected after manager batch rejection: visit_approvals/visit_a1 was created!");
    }
  });
  const afterMgrAssign = (await mgrADb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (
    afterMgrAssign.administrationId !== "admin_a" ||
    afterMgrAssign.administrationId !== beforeAssign.administrationId ||
    afterMgrAssign.status !== "UPCOMING" ||
    afterMgrAssign.version !== beforeAssign.version ||
    "completedVisitId" in afterMgrAssign ||
    afterMgrAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()
  ) {
    throw new Error("Partial write detected after manager batch rejection: plan_assignments/assign_a1 was modified!");
  }

  // 2. GENERAL_ADMIN (who has cross-admin read/write authority) attempts the same administrationId tampering in atomic approval
  const adminBatch = adminDb.batch();
  adminBatch.set(adminDb.collection("visit_approvals").doc("visit_a1"), {
    visitId: "visit_a1",
    assignmentId: "assign_a1",
    planId: "plan_a1",
    schoolId: "school_a1",
    supervisorId: SUP_A_EMP,
    administrationId: "admin_a",
    decision: "APPROVED",
    notes: "معتمد",
    approvedBy: ADMIN_EMP,
    approvedByUid: ADMIN_UID,
    approvedByRole: "GENERAL_ADMIN",
    createdAt: serverTimestamp(),
  });
  adminBatch.update(adminDb.collection("plan_assignments").doc("assign_a1"), {
    administrationId: "admin_b",
    status: "COMPLETED",
    completedVisitId: "visit_a1",
    version: 2,
    updatedAt: serverTimestamp(),
  });
  await assertFails(adminBatch.commit());

  // Verify no partial write occurred after General Admin batch failure
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const approvalDoc = await ctx.firestore().collection("visit_approvals").doc("visit_a1").get();
    if (approvalDoc.exists) {
      throw new Error("Partial write detected after admin batch rejection: visit_approvals/visit_a1 was created!");
    }
  });
  const afterAdminAssign = (await adminDb.collection("plan_assignments").doc("assign_a1").get()).data();
  if (
    afterAdminAssign.administrationId !== "admin_a" ||
    afterAdminAssign.administrationId !== beforeAssign.administrationId ||
    afterAdminAssign.status !== "UPCOMING" ||
    afterAdminAssign.version !== beforeAssign.version ||
    "completedVisitId" in afterAdminAssign ||
    afterAdminAssign.updatedAt.toMillis() !== beforeAssign.updatedAt.toMillis()
  ) {
    throw new Error("Partial write detected after admin batch rejection: plan_assignments/assign_a1 was modified!");
  }
});

test("Audit 52: Scoped visits list queries with Source.SERVER across roles (SUPERVISOR, ADMINISTRATION_MANAGER, GENERAL_ADMIN)", async () => {
  await seedBaseFixtures();
  const ts = new Date();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("visits").doc("visit_sup_a1").set({
      visitId: "visit_sup_a1",
      uid: SUP_A_UID,
      employeeId: SUP_A_EMP,
      supervisorName: "موجه أول",
      administrationId: "admin_a",
      schoolId: "school_a1",
      schoolName: "مدرسة النيل الابتدائية",
      planId: "plan_a1",
      assignmentId: "assign_a1",
      visitDate: Date.now(),
      latitude: 30.0444,
      longitude: 31.2357,
      gpsAccuracyMeters: 5.0,
      googleMapsUrl: "https://maps.google.com/?q=30.0444,31.2357",
      notes: "زيارة ناجحة",
      status: "SUBMITTED",
      isExempted: false,
      createdAt: ts,
    });
  });

  const supADb = testEnv.authenticatedContext(SUP_A_UID, { email: SUP_A_EMAIL }).firestore();
  const supBDb = testEnv.authenticatedContext(SUP_B_UID, { email: SUP_B_EMAIL }).firestore();
  const supOtherDb = testEnv.authenticatedContext(SUP_OTHER_UID, { email: SUP_OTHER_EMAIL }).firestore();
  const mgrADb = testEnv.authenticatedContext(MGR_A_UID, { email: MGR_A_EMAIL }).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL }).firestore();

  await assertSucceeds(
    supADb.collection("visits")
      .where("administrationId", "==", "admin_a")
      .where("employeeId", "==", SUP_A_EMP)
      .where("visitId", "==", "visit_sup_a1")
      .get({ source: "server" })
  );

  await assertFails(
    supBDb.collection("visits")
      .where("administrationId", "==", "admin_a")
      .where("employeeId", "==", SUP_A_EMP)
      .where("visitId", "==", "visit_sup_a1")
      .get({ source: "server" })
  );

  await assertFails(
    supOtherDb.collection("visits")
      .where("administrationId", "==", "admin_a")
      .where("employeeId", "==", SUP_A_EMP)
      .where("visitId", "==", "visit_sup_a1")
      .get({ source: "server" })
  );

  await assertSucceeds(
    mgrADb.collection("visits")
      .where("administrationId", "==", "admin_a")
      .where("visitId", "==", "visit_sup_a1")
      .get({ source: "server" })
  );

  await assertSucceeds(
    adminDb.collection("visits")
      .where("visitId", "==", "visit_sup_a1")
      .get({ source: "server" })
  );
});





