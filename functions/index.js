const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { logger } = require("firebase-functions");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");

initializeApp();

const MASTER_ADMIN_EMAIL = "minod9349@gmail.com";
const ALLOWED_TYPES = new Set(["RING_PHONE", "STOP_RING", "SOS_EMERGENCY", "WATCH_PING"]);

/**
 * Checks whether the sender is allowed to wake or ring the target account.
 * Master Admin is always authorized; otherwise sender must be in target's
 * friends list or share a group with target.
 */
function isSenderAuthorized(targetData, senderUserId, senderEmail, senderFriendCode) {
  const cleanSenderEmail = (senderEmail || "").trim().toLowerCase();
  if (cleanSenderEmail === MASTER_ADMIN_EMAIL) {
    return true;
  }
  const cleanSenderId = (senderUserId || "").trim();
  const cleanSenderCode = (senderFriendCode || "").trim().toUpperCase().replace(/-/g, "");

  const friends = Array.isArray(targetData.friends) ? targetData.friends : [];
  for (const f of friends) {
    if (!f || typeof f !== "object") continue;
    if (cleanSenderId && f.id === cleanSenderId) return true;
    if (cleanSenderEmail && typeof f.email === "string" && f.email.trim().toLowerCase() === cleanSenderEmail) return true;
    if (
      cleanSenderCode &&
      typeof f.friendCode === "string" &&
      f.friendCode.trim().toUpperCase().replace(/-/g, "") === cleanSenderCode
    ) {
      return true;
    }
  }

  const groups = Array.isArray(targetData.groups) ? targetData.groups : [];
  for (const g of groups) {
    if (!g || typeof g !== "object") continue;
    const members = Array.isArray(g.memberIds) ? g.memberIds : [];
    if (cleanSenderId && members.includes(cleanSenderId)) return true;
  }

  return false;
}

/**
 * Resolves the target account document in `accounts/{emailLower}` either by direct
 * lowercase email or by querying `userId == targetUserId`.
 */
async function resolveTargetAccount(db, targetEmail, targetUserId) {
  const cleanEmail = (targetEmail || "").trim().toLowerCase();
  if (cleanEmail && cleanEmail.includes("@")) {
    const directSnap = await db.collection("accounts").doc(cleanEmail).get();
    if (directSnap.exists) {
      return directSnap;
    }
  }
  const cleanUserId = (targetUserId || "").trim();
  if (cleanUserId) {
    const querySnap = await db
      .collection("accounts")
      .where("userId", "==", cleanUserId)
      .limit(1)
      .get();
    if (!querySnap.empty) {
      return querySnap.docs[0];
    }
  }
  return null;
}

/**
 * High-priority FCM Data Push Relay for PinPulse.
 *
 * Triggered whenever an authenticated PinPulse device creates a transient document
 * in `wakeSignals/{signalId}`. Dispatches an Android high-priority data-only FCM
 * message to wake the target device out of Android Doze sleep, then deletes the
 * signal document immediately.
 */
exports.dispatchWakeSignal = onDocumentCreated(
  {
    document: "wakeSignals/{signalId}",
    region: "europe-west1",
    memory: "256MiB",
    maxInstances: 20,
  },
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const db = getFirestore();
    const signal = snap.data() || {};

    try {
      const type = String(signal.type || "").trim().toUpperCase();
      if (!ALLOWED_TYPES.has(type)) {
        logger.warn("Ignoring unknown wakeSignal type", { type, id: snap.id });
        return;
      }

      const targetSnap = await resolveTargetAccount(db, signal.targetEmail, signal.targetUserId);
      if (!targetSnap) {
        logger.info("No target account doc found for wakeSignal", {
          type,
          targetUserId: signal.targetUserId || "",
        });
        return;
      }

      const targetData = targetSnap.data() || {};
      const fcmToken = typeof targetData.fcmToken === "string" ? targetData.fcmToken.trim() : "";
      if (!fcmToken) {
        logger.info("Target account has no FCM token yet", { targetDoc: targetSnap.id, type });
        return;
      }

      if (
        !isSenderAuthorized(
          targetData,
          signal.senderUserId,
          signal.senderEmail,
          signal.senderFriendCode
        )
      ) {
        logger.warn("Blocked unauthorized wakeSignal", {
          type,
          senderEmail: signal.senderEmail || "",
          targetDoc: targetSnap.id,
        });
        return;
      }

      const dataPayload = {
        type,
        ringId: String(signal.ringId || ""),
        callerId: String(signal.senderUserId || ""),
        callerName: String(signal.senderName || "Friend"),
        callerCode: String(signal.senderFriendCode || ""),
        callerEmail: String(signal.senderEmail || ""),
        message: String(signal.message || ""),
        adminOverride: signal.adminOverride === true && String(signal.senderEmail || "").toLowerCase() === MASTER_ADMIN_EMAIL
          ? "true"
          : "false",
        timestamp: String(signal.createdAt || Date.now()),
      };

      await getMessaging().send({
        token: fcmToken,
        android: {
          priority: "high",
          ttl: 45 * 1000,
        },
        data: dataPayload,
      });

      logger.info("Dispatched high-priority FCM wake signal", {
        type,
        targetDoc: targetSnap.id,
        ringId: dataPayload.ringId,
      });
    } catch (err) {
      const code = err && err.code ? String(err.code) : "";
      logger.warn("Failed to dispatch FCM wake signal", {
        signalId: snap.id,
        code,
        message: err ? err.message : String(err),
      });

      // Prune dead FCM token so we don't keep targeting an uninstalled app token
      if (
        code === "messaging/registration-token-not-registered" ||
        code === "messaging/invalid-registration-token"
      ) {
        try {
          const targetSnap = await resolveTargetAccount(db, signal.targetEmail, signal.targetUserId);
          if (targetSnap) {
            await targetSnap.ref.update({ fcmToken: null });
          }
        } catch (_cleanupErr) {}
      }
    } finally {
      // Always clean up transient wake signal document
      try {
        await snap.ref.delete();
      } catch (_delErr) {}
    }
  }
);
