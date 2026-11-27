import CryptoJS from 'crypto-js'

export const LOGIN_BASIC_AUTH = 'Basic cGlnOlRwYW0xMjM0NTYh'

/** Match the existing Pig login protocol: Latin1 key/IV, AES-CFB, no padding, Base64 ciphertext. */
export function encryptLoginPassword(password: string): string {
  const key = CryptoJS.enc.Latin1.parse('thanks,pig4cloud')
  return CryptoJS.AES.encrypt(password, key, {
    iv: key.clone(),
    mode: CryptoJS.mode.CFB,
    padding: CryptoJS.pad.NoPadding,
  }).toString()
}
