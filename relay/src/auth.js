import { playerCertificateKeys, profilePropertyKeys } from "./keys.js";

const unb64 = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));

async function verify(keys, hash, signature, data) {
  const algorithm = { name: "RSASSA-PKCS1-v1_5", hash };
  for (const k of keys) {
    const key = await crypto.subtle.importKey("spki", unb64(k), algorithm, false, ["verify"]);
    if (await crypto.subtle.verify(algorithm, key, signature, data)) return true;
  }
  return false;
}

/** Prüft Profil und Skin, wie sie Mojangs Sitzungsserver signiert herausgibt. */
export async function readProfile(value, signature, extraKey) {
  const keys = extraKey ? [...profilePropertyKeys, extraKey] : profilePropertyKeys;
  if (!await verify(keys, "SHA-1", unb64(signature), new TextEncoder().encode(value))) return null;
  const p = JSON.parse(new TextDecoder().decode(unb64(value)));
  return { id: p.profileId, name: p.profileName, time: p.timestamp, skin: (p.textures?.SKIN?.url ?? "").replace("http://", "https://") };
}

/**
 * Beweist, wer am anderen Ende spielt: Mojang bürgt mit dem Spielerzertifikat für den Schlüssel, und der
 * Spieler unterschreibt damit unsere Zufallszahl. Der Rechnername ist Teil der Unterschrift, damit eine
 * fremde Vermittlung sie nicht weiterverwenden kann.
 */
export async function verifyPlayer({ value, signature, key, expires, keySignature, proof }, nonce, host, extraKey) {
  const p = await readProfile(value, signature, extraKey);
  const now = Date.now();
  if (!p || now - p.time > 86_400_000 || !(expires > now)) return null;
  const spki = unb64(key), payload = new Uint8Array(24 + spki.length), view = new DataView(payload.buffer);
  for (let i = 0; i < 16; i++) payload[i] = parseInt(p.id.slice(2 * i, 2 * i + 2), 16);
  view.setBigInt64(16, BigInt(expires));
  payload.set(spki, 24);
  const certKeys = extraKey ? [...playerCertificateKeys, extraKey] : playerCertificateKeys;
  if (!await verify(certKeys, "SHA-1", unb64(keySignature), payload)) return null;
  const message = new TextEncoder().encode(`blockphone-login\n${host}\n${nonce}`);
  return await verify([key], "SHA-256", unb64(proof), message) ? p : null;
}
