/**
 * 日记加密（与手机端 DiaryStore.kt 完全兼容）：
 *  - 数据密钥：PBKDF2-HMAC-SHA256(密码, "yiri.diary.enc.v1", 120000 次, 32 字节)
 *  - 密文：AES-256-GCM，格式 iv(12) + ciphertext + tag(16)；字符串再 Base64（NO_WRAP）
 *  - 密码凭据：PBKDF2-HMAC-SHA256(密码, salt, 100000 次, 32 字节) 转十六进制；旧版 sha256(salt + ":" + 密码)
 */
const crypto = require('crypto');

const KEY_ITERATIONS = 120000;
const KEY_SALT = 'yiri.diary.enc.v1';
const AUTH_ITERATIONS = 100000;

function deriveKey(password) {
  return crypto.pbkdf2Sync(String(password), Buffer.from(KEY_SALT, 'utf8'), KEY_ITERATIONS, 32, 'sha256');
}

function encryptBytes(key, data) {
  const buf = Buffer.isBuffer(data) ? data : Buffer.from(data);
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const ct = Buffer.concat([cipher.update(buf), cipher.final()]);
  const tag = cipher.getAuthTag();
  return Buffer.concat([iv, ct, tag]);
}

function decryptBytes(key, all) {
  const buf = Buffer.isBuffer(all) ? all : Buffer.from(all);
  if (!key || buf.length <= 28) return null;
  try {
    const iv = buf.subarray(0, 12);
    const tag = buf.subarray(buf.length - 16);
    const ct = buf.subarray(12, buf.length - 16);
    const d = crypto.createDecipheriv('aes-256-gcm', key, iv);
    d.setAuthTag(tag);
    return Buffer.concat([d.update(ct), d.final()]);
  } catch (_) { return null; }
}

function encryptString(key, plain) {
  try { return encryptBytes(key, Buffer.from(String(plain), 'utf8')).toString('base64'); } catch (_) { return null; }
}

function decryptString(key, b64) {
  try {
    const bytes = decryptBytes(key, Buffer.from(String(b64 || ''), 'base64'));
    return bytes ? bytes.toString('utf8') : null;
  } catch (_) { return null; }
}

function authHash(salt, password) {
  return crypto.pbkdf2Sync(String(password), String(salt), AUTH_ITERATIONS, 32, 'sha256').toString('hex');
}

function legacyHash(salt, password) {
  return crypto.createHash('sha256').update(String(salt) + ':' + String(password), 'utf8').digest('hex');
}

function makeCredential(password, prevVer = 0, now = Date.now()) {
  const salt = crypto.randomBytes(16).toString('hex');
  const hash = authHash(salt, password);
  const ver = Math.max(now, Number(prevVer || 0) + 1);
  return { salt, hash, algo: 'pbkdf2', ver };
}

function verifyCredential(auth, password) {
  if (!auth || !auth.salt || !auth.hash) return false;
  const test = String(auth.algo || 'sha256') === 'pbkdf2'
    ? authHash(auth.salt, password)
    : legacyHash(auth.salt, password);
  const a = Buffer.from(String(auth.hash), 'utf8');
  const b = Buffer.from(test, 'utf8');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

module.exports = { deriveKey, encryptBytes, decryptBytes, encryptString, decryptString, authHash, legacyHash, makeCredential, verifyCredential };
