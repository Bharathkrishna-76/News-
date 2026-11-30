const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ADMIN_UID = "admin_echo";
const ADMIN_EMAIL = "echo.cloud76@gmail.com";
const ALICE_UID = "alice_123";
const ALICE_EMAIL = "alice@test.com";
const BOB_UID = "bob_456";
const BOB_EMAIL = "bob@test.com";
const REPORTER_UID = "reporter_789";
const REPORTER_EMAIL = "reporter@test.com";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function tsNow() {
  return new Date(Date.now() - 1000);
}

function adminContext() {
  return testEnv.authenticatedContext(ADMIN_UID, {
    email: ADMIN_EMAIL,
    email_verified: true,
  });
}

function verifiedContext(uid, email) {
  return testEnv.authenticatedContext(uid, {
    email,
    email_verified: true,
  });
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

// --- 1. UNAUTHENTICATED ACCESS REJECTION ---

test("Unauthenticated caller cannot read or write any collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("news_articles").get());
  await assertFails(unauthDb.collection("deleted_article_ids").get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(unauthDb.collection("comments").get());
  await assertFails(unauthDb.collection("watch_time_logs").get());
  await assertFails(unauthDb.collection("user_streaks").get());
  await assertFails(unauthDb.collection("app_config").doc("general").get());
  await assertFails(unauthDb.collection("app_config").doc("general").set({ appName: "Hack" }));
});

// --- 2. EMAIL SPOOFING PROTECTION ---

test("Unverified email matching SuperAdmin is rejected", async () => {
  const spoofAdminDb = testEnv.authenticatedContext("spoof_uid", {
    email: ADMIN_EMAIL,
    email_verified: false,
  }).firestore();

  await assertFails(
    spoofAdminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      isAppSuspended: true,
      termsAndConditionsNote: "Spoofed",
      updatedAt: tsNow(),
    })
  );
  await assertFails(spoofAdminDb.collection("users").get());
});

// --- 3. APP CONFIG & TERMS / SUSPEND KILLSWITCH ---

test("SuperAdmin can update app_config (suspend & termsAndConditionsNote); Reader can read general but cannot modify", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();

  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      isAppSuspended: true,
      suspensionMessage: "Emergency maintenance",
      termsAndConditionsNote: "Updated CityVoice Terms v2",
      updatedAt: tsNow(),
    })
  );

  await assertSucceeds(aliceDb.collection("app_config").doc("general").get());
  await assertFails(aliceDb.collection("app_config").get());
  await assertFails(
    aliceDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      isAppSuspended: false,
      termsAndConditionsNote: "Bypassed terms",
      updatedAt: tsNow(),
    })
  );

  // Pre-existing legacy fields in app_config/general must not block SuperAdmin canonical set() overwrite
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("app_config").doc("general").set({
      appName: "CityVoice",
      suspended: false,
      downloadUrl: "https://old-legacy.example.com/app.apk",
      createdAt: tsNow(),
      termsAndConditionsNote: "Legacy Terms",
    });
  });

  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      tagline: "Live Local News",
      latestVersion: "3.2.14",
      updateApkUrl: "https://drive.usercontent.google.com/download?id=1HCrk1&confirm=t&export=download",
      updateBroadcastActive: true,
      isUpdateForce: false,
      isAppSuspended: false,
      termsAndConditionsNote: "Updated CityVoice Terms v3",
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );
});

// --- 4. USERS PII ISOLATION & INVITE ACTIVATION ---

test("Users PII isolation, self-registration, privilege escalation guard, and invite activation", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const bobDb = verifiedContext(BOB_UID, BOB_EMAIL).firestore();
  const reporterDb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();

  // Alice can self-register as READER
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      email: ALICE_EMAIL,
      displayName: "Alice Reader",
      role: "READER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 0,
      licenseExpiresAtMillis: 0,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Bob cannot self-register as ADMIN or REPORTER without invite
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).set({
      email: BOB_EMAIL,
      displayName: "Evil Bob",
      role: "ADMIN",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 999,
      licenseExpiresAtMillis: 0,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).set({
      email: BOB_EMAIL,
      displayName: "Evil Reporter",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: 0,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      role: "REPORTER",
      updatedAt: tsNow(),
    })
  );

  // Alice can edit her own profile city/name
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice Updated",
      city: "Bengaluru",
      updatedAt: tsNow(),
    })
  );

  // Cross-user PII read & unfiltered users list rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").get());

  // SuperAdmin can register server-side license + invite reporter and list all users
  const inviteId = "invite_reporter_at_test_com";
  const licenseId = "lic_reporter_at_test_com";
  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc(licenseId).set({
      email: REPORTER_EMAIL,
      userId: "",
      displayName: "Rep One",
      role: "REPORTER",
      licenseDays: 30,
      expiresAtMillis: 0,
      status: "GRANTED",
      isActive: true,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("users").doc(inviteId).set({
      email: REPORTER_EMAIL,
      displayName: "Rep One",
      role: "REPORTER",
      isActive: true,
      status: "INVITED",
      invitedBy: ADMIN_EMAIL,
      licenseDays: 30,
      licenseExpiresAtMillis: 0,
      inviteToken: "inv_1234",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(adminDb.collection("users").get());

  // Reporter can read own email invite query, activate own UID doc, and delete consumed invite
  await assertSucceeds(reporterDb.collection("users").where("email", "==", REPORTER_EMAIL).get());
  await assertSucceeds(
    reporterDb.collection("users").doc(REPORTER_UID).set({
      email: REPORTER_EMAIL,
      displayName: "Rep One",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 30 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(reporterDb.collection("users").doc(inviteId).delete());
});

// --- 5. NEWS ARTICLES, DELETED TOMBSTONES, ENGAGEMENT ---

test("Articles & tombstones: active staff publish/edit/delete, blocked staff fails, reader only increments view/like", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const reporterDb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();

  // Setup active reporter
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(REPORTER_UID).set({
      email: REPORTER_EMAIL,
      displayName: "Active Rep",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    });
  });

  // Active reporter can publish an article with authorId == uid
  await assertSucceeds(
    reporterDb.collection("news_articles").doc("article_1").set({
      title: "Metro Opens Today",
      content: "Full downtown corridor opens cleanly.",
      summary: "Metro launches",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Active Rep",
      authorId: REPORTER_UID,
      viewsCount: 0,
      likesCount: 0,
      totalWatchTimeSeconds: 0,
      watchSessionsCount: 0,
      likedBy: [],
      isRealEngagementInitialized: true,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Reader cannot create or edit article content or inject ghost fields
  await assertFails(
    aliceDb.collection("news_articles").doc("article_bad").set({
      title: "Fake",
      content: "Fake",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Alice",
      authorId: ALICE_UID,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    aliceDb.collection("news_articles").doc("article_1").update({
      title: "Hacked Title",
      updatedAt: tsNow(),
    })
  );

  // Reader CAN increment view by +1 and toggle own UID like
  await assertSucceeds(
    aliceDb.collection("news_articles").doc("article_1").update({
      viewsCount: 1,
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("news_articles").doc("article_1").update({
      likesCount: 1,
      likedBy: [ALICE_UID],
      updatedAt: tsNow(),
    })
  );
  // Reader cannot spoof someone else in likedBy
  await assertFails(
    aliceDb.collection("news_articles").doc("article_1").update({
      likesCount: 2,
      likedBy: [ALICE_UID, BOB_UID],
      updatedAt: tsNow(),
    })
  );

  // Blocking reporter revokes publishing immediately
  await assertSucceeds(
    adminDb.collection("users").doc(REPORTER_UID).update({
      isActive: false,
      status: "BLOCKED",
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    reporterDb.collection("news_articles").doc("article_blocked").set({
      title: "Blocked Publish",
      content: "Should fail",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Active Rep",
      authorId: REPORTER_UID,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // SuperAdmin can delete and add tombstone
  await assertSucceeds(adminDb.collection("news_articles").doc("article_1").delete());
  await assertSucceeds(
    adminDb.collection("deleted_article_ids").doc("article_1").set({
      id: "article_1",
      deletedAt: tsNow(),
    })
  );
  await assertFails(
    aliceDb.collection("deleted_article_ids").doc("article_1").set({
      id: "article_1",
      deletedAt: tsNow(),
    })
  );
});

// --- 6. COMMENTS, WATCH TIME LOGS, AND STREAKS ---

test("Comments, Watch Time Logs, and User Streaks enforce ownership and strict query scoping", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const bobDb = verifiedContext(BOB_UID, BOB_EMAIL).firestore();

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("news_articles").doc("art_100").set({
      title: "Civic Report",
      content: "Details here",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Admin",
      authorId: ADMIN_UID,
      viewsCount: 0,
      likesCount: 0,
      totalWatchTimeSeconds: 0,
      watchSessionsCount: 0,
      likedBy: [],
      createdAt: tsNow(),
      updatedAt: tsNow(),
    });
  });

  // Comments: Alice can comment on existing article; Bob cannot delete Alice's comment
  await assertSucceeds(
    aliceDb.collection("comments").doc("c_1").set({
      articleId: "art_100",
      articleTitle: "Civic Report",
      userName: "Alice",
      userEmail: ALICE_EMAIL,
      userId: ALICE_UID,
      commentText: "Great report!",
      clientTimestampMillis: Date.now(),
      createdAt: tsNow(),
    })
  );
  await assertFails(bobDb.collection("comments").doc("c_1").delete());
  await assertSucceeds(aliceDb.collection("comments").doc("c_1").delete());

  // Watch Time Logs: Alice creates own log; unfiltered list rejected for non-admin; scoped list succeeds
  await assertSucceeds(
    aliceDb.collection("watch_time_logs").doc("wt_1").set({
      articleId: "art_100",
      articleTitle: "Civic Report",
      authorName: "Admin",
      category: "Local",
      userId: ALICE_UID,
      userName: "Alice",
      userEmail: ALICE_EMAIL,
      durationSeconds: 45,
      recordedAtMillis: Date.now(),
      createdAt: tsNow(),
    })
  );
  await assertFails(bobDb.collection("watch_time_logs").doc("wt_1").get());
  await assertFails(aliceDb.collection("watch_time_logs").get());
  await assertSucceeds(aliceDb.collection("watch_time_logs").where("userId", "==", ALICE_UID).get());
  await assertSucceeds(adminDb.collection("watch_time_logs").get());

  // User Streaks: Alice writes own streak doc; Bob blocked; Admin lists all
  await assertSucceeds(
    aliceDb.collection("user_streaks").doc(ALICE_UID).set({
      userId: ALICE_UID,
      userName: "Alice",
      userEmail: ALICE_EMAIL,
      role: "READER",
      currentStreakDays: 3,
      longestStreakDays: 5,
      totalActiveDays: 7,
      todayReadStoriesCount: 2,
      lastActiveDate: "2026-11-13",
      activeDates: ["2026-11-11", "2026-11-12", "2026-11-13"],
      lastActiveMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(bobDb.collection("user_streaks").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("user_streaks").get());
  await assertSucceeds(aliceDb.collection("user_streaks").where("userId", "==", ALICE_UID).get());
  await assertSucceeds(adminDb.collection("user_streaks").get());
});

// --- 7. NEW USER SIGNUP VISIBILITY OF OLD FEED & MULTI-DOT INVITES ---

test("New user signing up immediately sees all pre-published old feed articles and multi-dot reporter invite activates cleanly", async () => {
  const adminDb = adminContext().firestore();
  const newUserUid = "new_signup_user_901";
  const newUserEmail = "new.user.reader@example.com";
  const newUserDb = verifiedContext(newUserUid, newUserEmail).firestore();

  // Admin published articles BEFORE the new user ever existed
  await assertSucceeds(
    adminDb.collection("news_articles").doc("old_story_1").set({
      title: "Historical Archive Report",
      content: "Published weeks before new user joined.",
      summary: "Archive summary",
      category: "Civic",
      language: "English",
      newsType: "FEED",
      authorName: "CityVoice Admin",
      authorId: ADMIN_UID,
      viewsCount: 42,
      likesCount: 7,
      totalWatchTimeSeconds: 180,
      watchSessionsCount: 10,
      likedBy: [],
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("news_articles").doc("old_story_2").set({
      title: "City Bridge Opening",
      content: "Second pre-existing feed item.",
      summary: "Bridge opens",
      category: "Local",
      language: "English",
      newsType: "BREAKING",
      isBreaking: true,
      authorName: "CityVoice Admin",
      authorId: ADMIN_UID,
      viewsCount: 15,
      likesCount: 2,
      totalWatchTimeSeconds: 60,
      watchSessionsCount: 3,
      likedBy: [],
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Brand-new reader registers their own profile and immediately lists all news_articles
  await assertSucceeds(
    newUserDb.collection("users").doc(newUserUid).set({
      email: newUserEmail,
      displayName: "New Reader",
      role: "READER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 0,
      licenseExpiresAtMillis: 0,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  const feedSnapshot = await assertSucceeds(newUserDb.collection("news_articles").get());
  const ids = feedSnapshot.docs.map((d) => d.id);
  if (!ids.includes("old_story_1") || !ids.includes("old_story_2")) {
    throw new Error(`Expected both old_story_1 and old_story_2, got: ${ids.join(", ")}`);
  }

  // Reader still cannot seed or tamper with news_articles
  await assertFails(
    newUserDb.collection("news_articles").doc("seed_hack").set({
      title: "Unauthorized Seed",
      content: "Should be denied",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "New Reader",
      authorId: newUserUid,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Multi-dot email invite activation check
  const multiDotUid = "rep_multidot_uid";
  const multiDotEmail = "john.doe.jr@sub.test.com";
  const multiDotInviteId = "invite_john_doe_jr_at_sub_test_com";
  const multiDotLicenseId = "lic_john_doe_jr_at_sub_test_com";
  const multiDotDb = verifiedContext(multiDotUid, multiDotEmail).firestore();

  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc(multiDotLicenseId).set({
      email: multiDotEmail,
      userId: "",
      displayName: "John Doe Jr",
      role: "REPORTER",
      licenseDays: 30,
      expiresAtMillis: 0,
      status: "GRANTED",
      isActive: true,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("users").doc(multiDotInviteId).set({
      email: multiDotEmail,
      displayName: "John Doe Jr",
      role: "REPORTER",
      isActive: true,
      status: "INVITED",
      invitedBy: ADMIN_EMAIL,
      licenseDays: 30,
      licenseExpiresAtMillis: 0,
      inviteToken: "inv_multidot",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    multiDotDb.collection("users").doc(multiDotUid).set({
      email: multiDotEmail,
      displayName: "John Doe Jr",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 30 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(multiDotDb.collection("users").doc(multiDotInviteId).delete());
});

// --- 8. BRAND KIT CUSTOM FONTS (.ttf / .otf) ---

test("Custom brand fonts: SuperAdmin can upload/delete, signed-in readers can read, readers cannot mutate, and invalid payloads fail", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const fontDocId = "font_royal_headline_1760000";
  const validFont = {
    name: "Royal Headline Display Custom",
    fileName: "royal_headline.ttf",
    format: "ttf",
    fontDataBase64: "gz:H4sIAAAAAAAAAwAAAAAAAAAAAA==",
    fileSizeBytes: 24576,
    createdBy: ADMIN_EMAIL,
    createdAtMillis: Date.now(),
    updatedAt: tsNow(),
  };

  // Unauthenticated caller rejected
  await assertFails(unauthDb.collection("custom_fonts").get());

  // Reader cannot upload custom font
  await assertFails(aliceDb.collection("custom_fonts").doc(fontDocId).set(validFont));

  // Invalid format rejected even for SuperAdmin
  await assertFails(
    adminDb.collection("custom_fonts").doc("font_bad_exe").set({
      ...validFont,
      format: "exe",
    })
  );

  // SuperAdmin uploads valid custom font cleanly
  await assertSucceeds(adminDb.collection("custom_fonts").doc(fontDocId).set(validFont));

  // Reader can list and get uploaded custom fonts
  const snap = await assertSucceeds(aliceDb.collection("custom_fonts").get());
  if (!snap.docs.some((d) => d.id === fontDocId)) {
    throw new Error("Expected reader to see uploaded custom font");
  }
  await assertSucceeds(aliceDb.collection("custom_fonts").doc(fontDocId).get());

  // SuperAdmin can apply long custom font name (>40 chars, <=80 chars) as defaultFontFamily
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      defaultFontFamily: "Royal Headline Display Custom Font Family Edition",
      isAppSuspended: false,
      termsAndConditionsNote: "Updated CityVoice Terms v4",
      updatedAt: tsNow(),
    })
  );

  // Reader cannot delete or update custom font
  await assertFails(aliceDb.collection("custom_fonts").doc(fontDocId).delete());

  // SuperAdmin can delete custom font
  await assertSucceeds(adminDb.collection("custom_fonts").doc(fontDocId).delete());
});

// --- 9. RETIRED APK UPLOAD COLLECTION (DENY BY DEFAULT) ---

test("Retired apk_releases collection: completely denied for all roles including SuperAdmin", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const reporterDb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const payload = {
    versionName: "3.2.18",
    versionCode: 36,
    fileName: "CityVoice_v3.2.18.apk",
    fileSizeBytes: 18452000,
    downloadUrl: "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.18/CityVoice_v3.2.18.apk",
    status: "STAGED",
    mandatory: false,
    uploadedBy: ADMIN_EMAIL,
    uploadedAtMillis: Date.now(),
    updatedAt: tsNow(),
  };

  await assertFails(unauthDb.collection("apk_releases").get());
  await assertFails(aliceDb.collection("apk_releases").get());
  await assertFails(reporterDb.collection("apk_releases").get());
  await assertFails(adminDb.collection("apk_releases").get());
  await assertFails(adminDb.collection("apk_releases").doc("rel_retired_1").set(payload));
});

// --- 10. SECURITY HARDENING: EXPIRED LICENSE, CROSS-REPORTER ISOLATION, STRICT HTTPS/YOUTUBE, BOUNDED WATCH, IMMUTABLE AUDIT LOGS ---

test("Security hardening: expired license denied, cross-reporter edit/delete denied, cleartext/non-YouTube URLs rejected, bounded watch delta, immutable audit logs", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const repADb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();
  const repBUid = "reporter_b_888";
  const repBEmail = "reporterb@test.com";
  const repBDb = verifiedContext(repBUid, repBEmail).firestore();
  const expiredRepUid = "reporter_expired_999";
  const expiredRepEmail = "expired@test.com";
  const expiredRepDb = verifiedContext(expiredRepUid, expiredRepEmail).firestore();

  // Seed Reporter A (active), Reporter B (active), and Expired Reporter (licenseExpiresAtMillis in past)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(REPORTER_UID).set({
      email: REPORTER_EMAIL,
      displayName: "Reporter A",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    });
    await db.collection("users").doc(repBUid).set({
      email: repBEmail,
      displayName: "Reporter B",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    });
    await db.collection("users").doc(expiredRepUid).set({
      email: expiredRepEmail,
      displayName: "Expired Reporter",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 1,
      licenseExpiresAtMillis: Date.now() - 60000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    });
  });

  // 1. Expired reporter license is rejected server-side even if isActive was still true
  await assertFails(
    expiredRepDb.collection("news_articles").doc("art_expired").set({
      title: "Expired Publish Attempt",
      content: "Should be blocked by server-side license expiry check",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Expired Reporter",
      authorId: expiredRepUid,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // 2. Reporter A publishes own story with valid HTTPS YouTube URL
  await assertSucceeds(
    repADb.collection("news_articles").doc("art_rep_a").set({
      title: "Reporter A Original",
      content: "Original body",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Reporter A",
      authorId: REPORTER_UID,
      youtubeUrl: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
      viewsCount: 0,
      likesCount: 0,
      totalWatchTimeSeconds: 10,
      watchSessionsCount: 1,
      likedBy: [],
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // 3. Invalid / non-YouTube / cleartext youtubeUrl is rejected
  await assertFails(
    repADb.collection("news_articles").doc("art_bad_yt").set({
      title: "Phishing Link",
      content: "Should be rejected",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Reporter A",
      authorId: REPORTER_UID,
      youtubeUrl: "https://evil.example.com/phish",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // 4. Reporter B CANNOT edit or delete Reporter A's article; Reporter A CAN edit own; SuperAdmin CAN moderate/delete any
  await assertFails(
    repBDb.collection("news_articles").doc("art_rep_a").update({
      title: "Hijacked by Reporter B",
      updatedAt: tsNow(),
    })
  );
  await assertFails(repBDb.collection("news_articles").doc("art_rep_a").delete());

  await assertSucceeds(
    repADb.collection("news_articles").doc("art_rep_a").update({
      title: "Reporter A Updated Own Story",
      updatedAt: tsNow(),
    })
  );

  // 5. Unbounded watch-time increment (> 86400s in one write) is rejected; valid bounded increment succeeds
  await assertFails(
    aliceDb.collection("news_articles").doc("art_rep_a").update({
      totalWatchTimeSeconds: 999999,
      watchSessionsCount: 2,
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("news_articles").doc("art_rep_a").update({
      totalWatchTimeSeconds: 130,
      watchSessionsCount: 2,
      updatedAt: tsNow(),
    })
  );

  // SuperAdmin can moderate & delete Reporter A's article
  await assertSucceeds(
    adminDb.collection("news_articles").doc("art_rep_a").update({
      title: "Admin Moderated Headline",
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(adminDb.collection("news_articles").doc("art_rep_a").delete());

  // 6. Cleartext http:// URLs are rejected in app_config
  await assertFails(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      updateApkUrl: "http://insecure.example.com/app.apk",
      isAppSuspended: false,
      termsAndConditionsNote: "Terms",
      updatedAt: tsNow(),
    })
  );

  // 7. Immutable security_audit_logs: signed-in user can append own log, cannot spoof actorUid, cannot read/modify/delete; SuperAdmin can read but CANNOT modify or delete
  await assertSucceeds(
    aliceDb.collection("security_audit_logs").doc("audit_1").set({
      actorUid: ALICE_UID,
      actorEmail: ALICE_EMAIL,
      action: "ADMIN_LOGIN_DENIED",
      targetId: "admin_portal",
      details: "Reader attempted staff portal",
      clientTimestampMillis: Date.now(),
      createdAt: tsNow(),
    })
  );
  await assertFails(
    aliceDb.collection("security_audit_logs").doc("audit_spoof").set({
      actorUid: ADMIN_UID,
      actorEmail: ADMIN_EMAIL,
      action: "FAKE_EVENT",
      createdAt: tsNow(),
    })
  );
  await assertFails(aliceDb.collection("security_audit_logs").get());
  await assertFails(aliceDb.collection("security_audit_logs").doc("audit_1").get());
  await assertSucceeds(adminDb.collection("security_audit_logs").get());
  await assertSucceeds(adminDb.collection("security_audit_logs").doc("audit_1").get());
  await assertFails(
    adminDb.collection("security_audit_logs").doc("audit_1").update({
      details: "Tampered audit trail",
    })
  );
  await assertFails(adminDb.collection("security_audit_logs").doc("audit_1").delete());
});

// --- 11. SERVER-SIDE REPORTER LICENSE ANTI-TAMPER REGISTRY & GITHUB RELEASES APP CONFIG ---

test("Server-side reporter_licenses prevents clock spoofing, self-extension, and stale-profile bypass; GitHub Releases config validated", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const repDb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();
  const repInviteId = "invite_reporter_at_test_com";
  const repLicenseId = "lic_reporter_at_test_com";

  // 1. Reporter/Reader CANNOT create, modify, list, or delete reporter_licenses
  await assertFails(
    repDb.collection("reporter_licenses").doc(repLicenseId).set({
      email: REPORTER_EMAIL,
      userId: REPORTER_UID,
      displayName: "Self Granted",
      role: "REPORTER",
      licenseDays: 3650,
      expiresAtMillis: Date.now() + 3650 * 86400000,
      status: "ACTIVE",
      isActive: true,
      grantedBy: REPORTER_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(repDb.collection("reporter_licenses").get());
  await assertFails(aliceDb.collection("reporter_licenses").get());

  // 2. SuperAdmin grants a 15-day license in server-side registry + invite doc
  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc(repLicenseId).set({
      email: REPORTER_EMAIL,
      userId: "",
      displayName: "Verified Rep",
      role: "REPORTER",
      licenseDays: 15,
      expiresAtMillis: 0,
      status: "GRANTED",
      isActive: true,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("users").doc(repInviteId).set({
      email: REPORTER_EMAIL,
      displayName: "Verified Rep",
      role: "REPORTER",
      isActive: true,
      status: "INVITED",
      invitedBy: ADMIN_EMAIL,
      licenseDays: 15,
      licenseExpiresAtMillis: 0,
      inviteToken: "inv_sec_15",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Reporter can read OWN server license doc, but Alice cannot read Reporter's license doc
  await assertSucceeds(repDb.collection("reporter_licenses").doc(repLicenseId).get());
  await assertFails(aliceDb.collection("reporter_licenses").doc(repLicenseId).get());

  // 3. Anti-clock-manipulation: Reporter tries to activate 15-day invite with 5-year spoofed expiry -> REJECTED!
  await assertFails(
    repDb.collection("users").doc(REPORTER_UID).set({
      email: REPORTER_EMAIL,
      displayName: "Verified Rep",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 15,
      licenseExpiresAtMillis: Date.now() + 1825 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Valid 15-day activation succeeds
  await assertSucceeds(
    repDb.collection("users").doc(REPORTER_UID).set({
      email: REPORTER_EMAIL,
      displayName: "Verified Rep",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 15,
      licenseExpiresAtMillis: Date.now() + 15 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Active reporter with valid server license can publish
  await assertSucceeds(
    repDb.collection("news_articles").doc("art_lic_ok").set({
      title: "Verified License Report",
      content: "Published under active server-registered license.",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Verified Rep",
      authorId: REPORTER_UID,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // 4. Server-side revocation overrides even if users/{uid} was left untouched/active!
  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc(repLicenseId).set({
      email: REPORTER_EMAIL,
      userId: REPORTER_UID,
      displayName: "Verified Rep",
      role: "REPORTER",
      licenseDays: 15,
      expiresAtMillis: Date.now() + 15 * 86400000,
      status: "REVOKED",
      isActive: false,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    repDb.collection("news_articles").doc("art_lic_revoked").set({
      title: "Revoked License Attempt",
      content: "Must be rejected by server-side reporter_licenses check.",
      category: "Local",
      language: "English",
      newsType: "FEED",
      authorName: "Verified Rep",
      authorId: REPORTER_UID,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Reporter cannot re-enable own server license
  await assertFails(
    repDb.collection("reporter_licenses").doc(repLicenseId).update({
      isActive: true,
      status: "ACTIVE",
      updatedAt: tsNow(),
    })
  );

  // 5. GitHub Releases fields in app_config/general validate strictly
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      githubRepoOwner: "cityvoice-org",
      githubRepoName: "CityVoice-Android",
      githubReleasesEnabled: true,
      githubAutoCheckEnabled: true,
      githubIncludePrereleases: false,
      updateSource: "GITHUB",
      latestVersion: "3.2.17",
      latestVersionCode: 35,
      updateApkUrl: "https://github.com/cityvoice-org/CityVoice-Android/releases/download/v3.2.17/CityVoice_v3.2.17_b35.apk",
      updateBroadcastActive: true,
      isUpdateForce: false,
      isAppSuspended: false,
      termsAndConditionsNote: "CityVoice Terms",
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );

  // Path traversal or invalid updateSource rejected even for SuperAdmin
  await assertFails(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      githubRepoOwner: "../evil/path",
      githubRepoName: "CityVoice",
      githubReleasesEnabled: true,
      updateSource: "GITHUB",
      isAppSuspended: false,
      termsAndConditionsNote: "CityVoice Terms",
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      updateSource: "UNTRUSTED_SOURCE",
      isAppSuspended: false,
      termsAndConditionsNote: "CityVoice Terms",
      updatedAt: tsNow(),
    })
  );

  // Signed-in reader can read GitHub Releases config to poll for updates
  const cfgSnap = await assertSucceeds(aliceDb.collection("app_config").doc("general").get());
  if (cfgSnap.data().githubRepoOwner !== "cityvoice-org" || cfgSnap.data().githubReleasesEnabled !== true) {
    throw new Error("Expected signed-in reader to read GitHub Releases config");
  }
});

// --- 12. ROLE-BASED LOGIN REGRESSION SUITE (NULL-SAFE GETS, LEGACY INVITES, READER->REPORTER UPGRADE, DIRECT SERVER LICENSE) ---

test("Role-based login: null-safe self invite/license lookup, legacy invite activation, reader-to-reporter upgrade, direct license activation, and revoked-license lockout", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const bobDb = verifiedContext(BOB_UID, BOB_EMAIL).firestore();

  // 1. Reading OWN non-existent invite_<self> and lic_<self> succeeds cleanly (exists === false)
  const aliceInvSnap = await assertSucceeds(aliceDb.collection("users").doc("invite_alice_at_test_com").get());
  if (aliceInvSnap.exists) throw new Error("Expected non-existent self invite to have exists === false");
  const aliceLicSnap = await assertSucceeds(aliceDb.collection("reporter_licenses").doc("lic_alice_at_test_com").get());
  if (aliceLicSnap.exists) throw new Error("Expected non-existent self license to have exists === false");

  // Reading ANOTHER user's invite or license (even if non-existent) is strictly DENIED
  await assertFails(bobDb.collection("users").doc("invite_alice_at_test_com").get());
  await assertFails(bobDb.collection("reporter_licenses").doc("lic_alice_at_test_com").get());

  // 2. Legacy invited reporter (only users/invite_<slug>, no reporter_licenses doc yet) activates cleanly
  const legacyUid = "legacy_rep_001";
  const legacyEmail = "legacy.rep@test.com";
  const legacyInviteId = "invite_legacy_rep_at_test_com";
  const legacyDb = verifiedContext(legacyUid, legacyEmail).firestore();

  await assertSucceeds(
    adminDb.collection("users").doc(legacyInviteId).set({
      email: legacyEmail,
      displayName: "Legacy Reporter",
      role: "REPORTER",
      isActive: true,
      status: "INVITED",
      invitedBy: ADMIN_EMAIL,
      licenseDays: 30,
      licenseExpiresAtMillis: 0,
      inviteToken: "inv_legacy",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    legacyDb.collection("users").doc(legacyUid).set({
      email: legacyEmail,
      displayName: "Legacy Reporter",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 30 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(legacyDb.collection("users").doc(legacyInviteId).delete());

  // 3. Existing READER upgraded to REPORTER via invite + server license using exact 6 keys
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      email: ALICE_EMAIL,
      displayName: "Alice Reader",
      role: "READER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 0,
      licenseExpiresAtMillis: 0,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // SuperAdmin registers active server license for Alice (even without invite doc)
  const aliceExpiry = Date.now() + 45 * 86400000;
  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc("lic_alice_at_test_com").set({
      email: ALICE_EMAIL,
      userId: ALICE_UID,
      displayName: "Alice Reporter",
      role: "REPORTER",
      licenseDays: 45,
      expiresAtMillis: aliceExpiry,
      status: "ACTIVE",
      isActive: true,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );

  // Alice cannot spoof longer expiry than granted
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      role: "REPORTER",
      licenseDays: 45,
      licenseExpiresAtMillis: Date.now() + 365 * 86400000,
      isActive: true,
      status: "ACTIVE",
      updatedAt: tsNow(),
    })
  );

  // Alice upgrades cleanly using authoritative server license values
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      role: "REPORTER",
      licenseDays: 45,
      licenseExpiresAtMillis: aliceExpiry,
      isActive: true,
      status: "ACTIVE",
      updatedAt: tsNow(),
    })
  );

  // 4. Revoked server license blocks activation even if invite doc was still present
  const revokedUid = "revoked_rep_002";
  const revokedEmail = "revoked.rep@test.com";
  const revokedDb = verifiedContext(revokedUid, revokedEmail).firestore();
  await assertSucceeds(
    adminDb.collection("users").doc("invite_revoked_rep_at_test_com").set({
      email: revokedEmail,
      displayName: "Revoked Rep",
      role: "REPORTER",
      isActive: true,
      status: "INVITED",
      invitedBy: ADMIN_EMAIL,
      licenseDays: 30,
      licenseExpiresAtMillis: 0,
      inviteToken: "inv_revoked",
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("reporter_licenses").doc("lic_revoked_rep_at_test_com").set({
      email: revokedEmail,
      userId: "",
      displayName: "Revoked Rep",
      role: "REPORTER",
      licenseDays: 30,
      expiresAtMillis: 0,
      status: "REVOKED",
      isActive: false,
      grantedBy: ADMIN_EMAIL,
      grantedAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    revokedDb.collection("users").doc(revokedUid).set({
      email: revokedEmail,
      displayName: "Revoked Rep",
      role: "REPORTER",
      isActive: true,
      status: "ACTIVE",
      licenseDays: 30,
      licenseExpiresAtMillis: Date.now() + 30 * 86400000,
      createdAt: tsNow(),
      updatedAt: tsNow(),
    })
  );
});

// --- 13. APP SUSPENSION KILLSWITCH & FULL 36-FIELD CANONICAL APP_CONFIG PARITY ---

test("App suspension killswitch: SuperAdmin atomic update succeeds even with legacy doc fields, full 36-field Kotlin payload succeeds, non-admin and tampered updates rejected", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();

  // Seed a legacy/dirty app_config/general doc (e.g. old downloadUrl/suspended/non-https updateApkUrl)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("app_config").doc("general").set({
      appName: "CityVoice",
      suspended: false,
      downloadUrl: "http://legacy-non-https.example.com/old.apk",
      updateApkUrl: "http://legacy-non-https.example.com/old.apk",
      isAppSuspended: false,
      termsAndConditionsNote: "Legacy Terms",
    });
  });

  // SuperAdmin atomic killswitch update MUST succeed cleanly even with legacy/dirty fields on existing doc
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").update({
      isAppSuspended: true,
      suspensionMessage: "Scheduled maintenance for 15 minutes",
      isUpdateForce: false,
      updateBroadcastActive: false,
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );

  // Reader/non-admin CANNOT toggle suspension killswitch
  await assertFails(
    aliceDb.collection("app_config").doc("general").update({
      isAppSuspended: false,
      suspensionMessage: "",
      isUpdateForce: false,
      updateBroadcastActive: false,
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );

  // Future timestamp on killswitch update is rejected
  await assertFails(
    adminDb.collection("app_config").doc("general").update({
      isAppSuspended: false,
      suspensionMessage: "",
      isUpdateForce: false,
      updateBroadcastActive: false,
      updatedAtMillis: Date.now(),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Full 36-field canonical Kotlin NewsRepository.updateAppConfig() payload succeeds
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      tagline: "Live Local News & Public Voice",
      aboutText: "Independent hyper-local news network.",
      helpContactEmail: "echo.cloud76@gmail.com",
      helpContactPhone: "+91 98450 12345",
      helplineAddress: "City Media Complex",
      appVersion: "v3.2.23",
      secretPin: "7676",
      customLogoUrl: "",
      defaultFontFamily: "Default",
      scrollingMarqueeText: "Welcome to CityVoice",
      latestVersion: "3.2.23",
      latestVersionCode: 41,
      updateTitle: "CityVoice Update",
      updateNotes: "Fixes app suspension sync",
      updateApkUrl: "https://github.com/Bharathkrishna-76/News-/releases/latest/download/CityVoice.apk",
      activeReleaseId: "gh_rel_41",
      activeDriveFileId: "",
      activeApkFileName: "CityVoice.apk",
      activeApkSizeBytes: 20480000,
      activeApkSha256: "abcdef0123456789",
      previousReleaseId: "",
      rollbackNotice: "",
      isUpdateForce: false,
      updateBroadcastActive: false,
      githubRepoOwner: "Bharathkrishna-76",
      githubRepoName: "News-",
      githubReleasesEnabled: true,
      githubAutoCheckEnabled: true,
      githubIncludePrereleases: false,
      updateSource: "GITHUB",
      isAppSuspended: true,
      suspensionMessage: "Scheduled maintenance",
      termsAndConditionsNote: "CityVoice Terms & Conditions",
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );
});






