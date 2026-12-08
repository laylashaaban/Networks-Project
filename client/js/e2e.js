'use strict';
/*
 * Additional feature #2: symmetric end-to-end encryption.
 *
 * - Algorithm: XSalsa20-Poly1305 ("secretbox" from the TweetNaCl library):
 *   symmetric authenticated encryption = confidentiality + tamper detection.
 * - Key: 32 bytes derived on the phone from a passphrase the chat members agree on
 *   in person (pre-shared key). The passphrase and key NEVER leave the phone.
 * - Every message uses a fresh random 24-byte nonce.
 * - Wire format of an encrypted body:  base64( nonce[24] || ciphertext+tag )
 *   and the message carries enc=true. The server only stores/forwards this text.
 *
 * Why TweetNaCl and not the browser's crypto.subtle? Phones only allow crypto.subtle on
 * https:// pages, and our LAN server is plain http://. crypto.getRandomValues (used for
 * nonces) works everywhere.
 */
const E2E = {
  /** Same passphrase + same chat => same key on every phone. Hashing is repeated to slow down guessing. */
  deriveKey(chatId, passphrase) {
    let h = nacl.hash(utf8Encoder.encode('cmp-e2e-v1|' + chatId + '|' + passphrase)); // SHA-512
    for (let i = 0; i < 5000; i++) h = nacl.hash(h);
    return h.slice(0, nacl.secretbox.keyLength); // 32 bytes
  },

  encrypt(key, plaintext) {
    const nonce = nacl.randomBytes(nacl.secretbox.nonceLength);
    const box = nacl.secretbox(utf8Encoder.encode(plaintext), nonce, key);
    const out = new Uint8Array(nonce.length + box.length);
    out.set(nonce);
    out.set(box, nonce.length);
    return toBase64(out);
  },

  /** Returns the text, or null if the key is wrong or the message was tampered with. */
  decrypt(key, body) {
    try {
      const all = fromBase64(body);
      const n = nacl.secretbox.nonceLength;
      if (all.length < n + nacl.secretbox.overheadLength) return null;
      const opened = nacl.secretbox.open(all.subarray(n), all.subarray(0, n), key);
      return opened ? utf8Decoder.decode(opened) : null;
    } catch (e) {
      return null;
    }
  },

  /** Short code members can compare out loud to check they typed the same passphrase. */
  fingerprint(key) {
    return Array.from(nacl.hash(key).slice(0, 3), (b) => b.toString(16).padStart(2, '0')).join('-').toUpperCase();
  },

  toHex(bytes) {
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  },

  fromHex(hex) {
    const out = new Uint8Array(hex.length / 2);
    for (let i = 0; i < out.length; i++) out[i] = parseInt(hex.substr(i * 2, 2), 16);
    return out;
  },
};

function toBase64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

function fromBase64(b64) {
  const s = atob(b64);
  const out = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
  return out;
}
