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

  // SuperAdmin can invite reporter and list all users
  const inviteId = "invite_reporter_at_test_com";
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
  const multiDotDb = verifiedContext(multiDotUid, multiDotEmail).firestore();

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

// --- 9. GOOGLE DRIVE APK RELEASES, ROLLOUT & ROLLBACK ---

test("APK Releases: strictly SuperAdmin-only, validates schema/status, and supports rollout & rollback on app_config", async () => {
  const adminDb = adminContext().firestore();
  const aliceDb = verifiedContext(ALICE_UID, ALICE_EMAIL).firestore();
  const reporterDb = verifiedContext(REPORTER_UID, REPORTER_EMAIL).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const relId1 = "rel_v3_2_15_b18";
  const validStagedRelease = {
    versionName: "3.2.15",
    versionCode: 18,
    packageName: "com.aistudio.cityvoice.vnmzqa",
    fileName: "CityVoice_v3.2.15.apk",
    fileSizeBytes: 18452000,
    sha256Checksum: "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    driveFileId: "1AbCdEfGhIjKlMnOpQrStUvWxYz",
    downloadUrl: "https://drive.usercontent.google.com/download?id=1AbCdEfGhIjKlMnOpQrStUvWxYz&export=download&confirm=t",
    releaseTitle: "CityVoice v3.2.15 Update",
    releaseNotes: "Google Drive release manager + seamless install",
    status: "STAGED",
    mandatory: false,
    uploadedBy: ADMIN_EMAIL,
    uploadedAtMillis: Date.now(),
    rolledOutAtMillis: 0,
    rolledBackAtMillis: 0,
    rollbackReason: "",
    updatedAt: tsNow(),
  };

  // Unauthenticated, reader, and reporter cannot read or write apk_releases
  await assertFails(unauthDb.collection("apk_releases").get());
  await assertFails(aliceDb.collection("apk_releases").get());
  await assertFails(aliceDb.collection("apk_releases").doc(relId1).set(validStagedRelease));
  await assertFails(reporterDb.collection("apk_releases").get());
  await assertFails(reporterDb.collection("apk_releases").doc(relId1).set(validStagedRelease));

  // Invalid payloads rejected even for SuperAdmin (bad status, versionCode <= 0, unknown field)
  await assertFails(
    adminDb.collection("apk_releases").doc("rel_bad_status").set({
      ...validStagedRelease,
      status: "HACKED_STATE",
    })
  );
  await assertFails(
    adminDb.collection("apk_releases").doc("rel_bad_code").set({
      ...validStagedRelease,
      versionCode: 0,
    })
  );
  await assertFails(
    adminDb.collection("apk_releases").doc("rel_extra_field").set({
      ...validStagedRelease,
      unexpectedSecret: "nope",
    })
  );

  // SuperAdmin creates STAGED release and reads release list
  await assertSucceeds(adminDb.collection("apk_releases").doc(relId1).set(validStagedRelease));
  const relSnap = await assertSucceeds(adminDb.collection("apk_releases").get());
  if (!relSnap.docs.some((d) => d.id === relId1)) {
    throw new Error("Expected SuperAdmin to list staged APK release");
  }
  await assertFails(aliceDb.collection("apk_releases").doc(relId1).get());

  // SuperAdmin rolls out release to all accounts (marks release ACTIVE & updates app_config/general)
  await assertSucceeds(
    adminDb.collection("apk_releases").doc(relId1).set({
      ...validStagedRelease,
      status: "ACTIVE",
      rolledOutAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      latestVersion: "3.2.15",
      latestVersionCode: 18,
      updateTitle: "CityVoice v3.2.15 Update",
      updateNotes: "Google Drive release manager + seamless install",
      updateApkUrl: validStagedRelease.downloadUrl,
      isUpdateForce: false,
      updateBroadcastActive: true,
      activeReleaseId: relId1,
      activeDriveFileId: validStagedRelease.driveFileId,
      activeApkFileName: validStagedRelease.fileName,
      activeApkSizeBytes: validStagedRelease.fileSizeBytes,
      activeApkSha256: validStagedRelease.sha256Checksum,
      previousReleaseId: "",
      rollbackNotice: "",
      isAppSuspended: false,
      termsAndConditionsNote: "Updated CityVoice Terms",
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );

  // Signed-in reader can read app_config/general to detect new build code
  const cfgDoc = await assertSucceeds(aliceDb.collection("app_config").doc("general").get());
  if (cfgDoc.data().latestVersionCode !== 18 || cfgDoc.data().activeReleaseId !== relId1) {
    throw new Error("Expected reader to see rolled-out latestVersionCode and activeReleaseId");
  }

  // SuperAdmin rolls back faulty release and halts broadcast
  await assertSucceeds(
    adminDb.collection("apk_releases").doc(relId1).set({
      ...validStagedRelease,
      status: "ROLLED_BACK",
      rolledBackAtMillis: Date.now(),
      rollbackReason: "Crash on older Android 11 device",
      updatedAt: tsNow(),
    })
  );
  await assertSucceeds(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      latestVersion: "3.2.14",
      latestVersionCode: 17,
      updateBroadcastActive: false,
      activeReleaseId: "",
      activeDriveFileId: "",
      activeApkFileName: "",
      activeApkSizeBytes: 0,
      activeApkSha256: "",
      previousReleaseId: "",
      rollbackNotice: "Crash on older Android 11 device",
      isAppSuspended: false,
      termsAndConditionsNote: "Updated CityVoice Terms",
      updatedAtMillis: Date.now(),
      updatedAt: tsNow(),
    })
  );

  // Reader cannot delete release; SuperAdmin can delete release
  await assertFails(aliceDb.collection("apk_releases").doc(relId1).delete());
  await assertSucceeds(adminDb.collection("apk_releases").doc(relId1).delete());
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

  // 6. Cleartext http:// URLs are rejected in app_config and apk_releases
  await assertFails(
    adminDb.collection("app_config").doc("general").set({
      appName: "CityVoice",
      updateApkUrl: "http://insecure.example.com/app.apk",
      isAppSuspended: false,
      termsAndConditionsNote: "Terms",
      updatedAt: tsNow(),
    })
  );
  await assertFails(
    adminDb.collection("apk_releases").doc("rel_http_bad").set({
      versionName: "3.2.17",
      versionCode: 35,
      fileName: "CityVoice.apk",
      fileSizeBytes: 1024,
      downloadUrl: "http://insecure.example.com/app.apk",
      status: "STAGED",
      mandatory: false,
      uploadedBy: ADMIN_EMAIL,
      uploadedAtMillis: Date.now(),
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



