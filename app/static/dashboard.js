"use strict";
const $ = (id) => document.getElementById(id);
const restrictionKeys = [
  "block_safe_boot",
  "block_factory_reset",
  "block_add_user",
];
const controls = {
  LOCK: "Lock",
  UNLOCK: "Unlock",
  INTERNET_BLOCK: "Block internet",
  INTERNET_UNBLOCK: "Unblock internet",
  UNINSTALL_BLOCK: "Protect from uninstall",
  UNINSTALL_ALLOW: "Allow uninstall",
  RELEASE_DEVICE_OWNER: "Release device owner",
};
let token = localStorage.getItem("sg.jwt"),
  deviceId = null,
  pairing = null,
  editingRule = null;
let sequence = 0,
  initial = true,
  hasRecovery = false;
function show(id, visible) {
  $(id).hidden = !visible;
}
function notice(text) {
  $("notice").textContent = text;
}
function eraseSecret() {
  $("plain").textContent = "";
  show("secret", false);
}
function screens() {
  show("auth", !token);
  show("logout", !!token);
  show("home", !!token && !deviceId);
  show("detail", !!token && !!deviceId);
}
function selectDevice(id) {
  sequence++;
  deviceId = id;
  initial = true;
  hasRecovery = false;
  eraseSecret();
  resetRule();
  $("message").value = "";
  notice("");
  screens();
  return refresh();
}
function signOut() {
  sequence++;
  token = null;
  localStorage.removeItem("sg.jwt");
  deviceId = null;
  pairing = null;
  eraseSecret();
  $("pairCode").textContent = "";
  show("pairQR", false);
  $("devices").replaceChildren();
  screens();
}
async function api(path, method = "GET", body) {
  const headers = {};
  if (token) headers.Authorization = "Bearer " + token;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const res = await fetch(path, {
    method,
    headers,
    body: JSON.stringify(body),
    cache: "no-store",
  });
  if (res.status === 204) return;
  const data = await res.json();
  if (!res.ok) {
    if (res.status === 401 && token) signOut();
    throw Error(
      typeof data.detail === "string"
        ? data.detail
        : JSON.stringify(data.detail),
    );
  }
  return data;
}
function run(fn) {
  return async (event) => {
    event?.preventDefault();
    try {
      await fn(event);
    } catch (err) {
      notice(err.message);
    }
  };
}
function button(text, fn) {
  const b = document.createElement("button");
  b.type = "button";
  b.textContent = text;
  b.onclick = run(fn);
  return b;
}
function element(tag, text) {
  const el = document.createElement(tag);
  el.textContent = text;
  return el;
}
function summary(d) {
  if (!d.state_reported_at)
    return (
      (d.is_online ? "Online" : "Offline") +
      " · Awaiting first phone status · Last seen " +
      new Date(d.last_seen).toLocaleString()
    );
  return [
    d.is_online ? "Online" : "Offline",
    d.battery === null ? "Battery unknown" : d.battery + "% battery",
    d.lock_state ? "Locked" : "Unlocked",
    d.internet_blocked ? "Internet blocked" : "Internet allowed",
    d.uninstall_protected ? "Uninstall protected" : "Uninstall allowed",
    "Last seen " + new Date(d.last_seen).toLocaleString(),
  ].join(" · ");
}
const base = () => "/devices/" + deviceId;
async function refresh() {
  if (!token) return;
  const current = ++sequence;
  if (!deviceId) {
    const devices = await api("/devices");
    if (current !== sequence) return;
    $("devices").replaceChildren(
      ...devices.map((d) => {
        const card = element("article", "");
        card.append(
          element("h2", d.name),
          element("p", summary(d)),
          button("Open device", () => selectDevice(d.id)),
        );
        return card;
      }),
    );
    if (!devices.length)
      $("devices").append(element("p", "Pair a phone to see its status here."));
    return;
  }
  const [d, history, rules, events] = await Promise.all(
    ["", "/commands", "/call-rules", "/events"].map((p) => api(base() + p)),
  );
  if (current !== sequence) return;
  $("deviceName").textContent = d.name;
  $("status").textContent =
    summary(d) +
    (d.state_reported_at
      ? " · Call mode " +
        d.call_mode +
        " · Device owner " +
        (d.device_owner_active ? "active" : "inactive")
      : "");
  $("reportedRestrictions").textContent = !d.state_reported_at
    ? "Awaiting first phone status"
    : "Reported by phone · " +
      restrictionKeys
        .map(
          (k) =>
            k.slice(6).replaceAll("_", " ") + (d[k] ? " blocked" : " allowed"),
        )
        .join(" · ");
  if (initial) {
    restrictionKeys.forEach((k) => ($(k).checked = d[k]));
    $("mode").value = d.call_mode;
    initial = false;
  }
  hasRecovery = d.recovery_version > 0;
  $("generate").textContent = hasRecovery ? "Regenerate code" : "Generate code";
  $("recoveryStatus").textContent = hasRecovery
    ? "Version " +
      d.recovery_version +
      (d.recovery_installed === d.recovery_version
        ? " installed on phone"
        : " waiting for phone confirmation")
    : "No code generated";
  $("history").replaceChildren(
    ...history.map((c) => {
      const row = element("tr", "");
      [
        c.id,
        c.type,
        c.status,
        new Date(c.created_at).toLocaleString(),
        c.detail || "—",
      ].forEach((v) => row.append(element("td", v)));
      return row;
    }),
  );
  $("rules").replaceChildren(
    ...rules.map((r) => {
      const li = element("li", r.phone_number + " · " + r.rule_type + " ");
      li.append(
        button("Edit", () => {
          editingRule = r.id;
          $("phone").value = r.phone_number;
          $("ruleType").value = r.rule_type;
          $("saveRule").textContent = "Save rule";
          show("cancelEdit", true);
        }),
        button("Delete", async () => {
          await api(base() + "/call-rules/" + r.id, "DELETE");
          resetRule();
          await refresh();
        }),
      );
      return li;
    }),
  );
  $("events").replaceChildren(
    ...events.map((e) =>
      element(
        "li",
        new Date(e.created_at).toLocaleString() + " · " + e.message,
      ),
    ),
  );
}
function resetRule() {
  editingRule = null;
  $("ruleForm").reset();
  $("saveRule").textContent = "Add rule";
  show("cancelEdit", false);
}
async function command(type, payload = {}) {
  const cmd = await api(base() + "/commands", "POST", { type, payload });
  notice("Queued command #" + cmd.id);
  await refresh();
}
$("credentials").onsubmit = run(async (e) => {
  const body = { email: $("email").value, password: $("password").value };
  if (e.submitter?.value === "register")
    await api("/auth/register", "POST", body);
  token = (await api("/auth/login", "POST", body)).access_token;
  localStorage.setItem("sg.jwt", token);
  $("password").value = "";
  await selectDevice(null);
});
$("logout").onclick = () => {
  signOut();
  notice("");
};
$("back").onclick = run(() => selectDevice(null));
$("pair").onclick = run(async () => {
  pairing = await api("/pairing/code", "POST");
  const canvas = $("pairQR"),
    cells = pairing.qr,
    scale = 6;
  canvas.width = canvas.height = cells.length * scale;
  const ctx = canvas.getContext("2d");
  cells.forEach((row, y) =>
    row.forEach((black, x) => {
      ctx.fillStyle = black ? "black" : "white";
      ctx.fillRect(x * scale, y * scale, scale, scale);
    }),
  );
  show("pairQR", true);
  tick();
});
function tick() {
  if (!pairing) return;
  const seconds = Math.max(
    0,
    Math.ceil((Date.parse(pairing.expires_at) - Date.now()) / 1000),
  );
  $("pairCode").textContent = seconds
    ? "Pairing " +
      pairing.code +
      " · Save offline recovery code " +
      pairing.recovery_code +
      " · " +
      Math.floor(seconds / 60) +
      ":" +
      String(seconds % 60).padStart(2, "0")
    : "Code expired";
  if (!seconds) {
    pairing = null;
    show("pairQR", false);
  }
}
Object.entries(controls).forEach(([type, label]) =>
  $("actions").append(
    button(label, async () => {
      if (
        type === "RELEASE_DEVICE_OWNER" &&
        !confirm("Release device ownership on this phone?")
      )
        return;
      await command(type);
    }),
  ),
);
$("modeForm").onsubmit = run(() =>
  command("CALL_MODE", { mode: $("mode").value }),
);
$("notifyForm").onsubmit = run(async () => {
  await command("NOTIFY", { message: $("message").value });
  $("message").value = "";
});
$("restrictionForm").onsubmit = run(() =>
  command(
    "SET_RESTRICTIONS",
    Object.fromEntries(restrictionKeys.map((k) => [k, $(k).checked])),
  ),
);
$("ruleForm").onsubmit = run(async () => {
  await api(
    base() + "/call-rules" + (editingRule ? "/" + editingRule : ""),
    editingRule ? "PUT" : "POST",
    { phone_number: $("phone").value, rule_type: $("ruleType").value },
  );
  resetRule();
  await refresh();
});
$("cancelEdit").onclick = resetRule;
$("generate").onclick = run(async () => {
  if (
    hasRecovery &&
    !confirm(
      "Replace the recovery code? Keep the old code until the phone confirms the new version.",
    )
  )
    return;
  const id = deviceId,
    session = token;
  $("generate").disabled = true;
  try {
    const data = await api(base() + "/recovery-code", "POST");
    if (id === deviceId && session === token) {
      $("plain").textContent = data.code;
      show("secret", true);
      await refresh();
    }
  } finally {
    $("generate").disabled = false;
  }
});
$("dismiss").onclick = eraseSecret;
$("copy").onclick = run(async () => {
  await navigator.clipboard.writeText($("plain").textContent);
  notice("Recovery code copied");
});
$("print").onclick = () => window.print();
$("unlink").onclick = run(async () => {
  if (confirm("Unlink this device and delete its ScreenGuard records?")) {
    await api(base(), "DELETE");
    await selectDevice(null);
  }
});
screens();
run(refresh)();
setInterval(tick, 1000);
async function poll() {
  try {
    if (!document.hidden) await refresh();
  } catch (err) {
    notice(err.message);
  }
  setTimeout(poll, 5000);
}
setTimeout(poll, 5000);
