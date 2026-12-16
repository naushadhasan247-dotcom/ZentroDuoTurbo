const { onValueCreated } = require("firebase-functions/v2/database");
const { initializeApp } = require("firebase-admin/app");
const { getMessaging } = require("firebase-admin/messaging");
initializeApp();

// Secret rooms live under /rooms, Direct ID chats (code starts with "DM-") under /open.
// Open Lobby members never store a push token, so lobby traffic never wakes anybody.
// fromZid lets the receiving phone ignore rings/voice from users it has blocked.
const send = async (members, from, data) => Promise.all(Object.values(members).filter((m) => m.uid !== from && m.token).map((m) =>
  getMessaging().send({ token: m.token, data, android: { priority: "high", ttl: 60000 } })));

for (const root of ["rooms", "open"]) {
  exports[root === "rooms" ? "duoRing" : "openDuoRing"] = onValueCreated(`/${root}/{code}/rings/{id}`, async (e) => {
    const v = e.data.val();
    const members = (await e.data.ref.parent.parent.child("members").get()).val() || {};
    await send(members, v.from, { type: v.kind === "free" ? "free" : "ring", code: e.params.code, fromZid: v.zid || "" });
    await e.data.ref.remove();
  });

  exports[root === "rooms" ? "duoVoice" : "openDuoVoice"] = onValueCreated(`/${root}/{code}/msgs/{id}`, async (e) => {
    const msg = e.data.val();
    if (msg.type !== "voice") return;
    const members = (await e.data.ref.parent.parent.child("members").get()).val() || {};
    await send(members, msg.from, { type: "voice", code: e.params.code, id: e.params.id, fromZid: msg.zid || "" });
  });
}
