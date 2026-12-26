'use strict';

globalThis.SealedCrypto = (() => {
  const maxPayload = 16384;
  const maxPacket = 12 + 1 + maxPayload + 16;
  class ProtocolError extends Error {}

  function encode(bytes) {
    return btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
  }

  function decode(value, size) {
    if (typeof value !== 'string' || value.length !== Math.ceil(size * 4 / 3) ||
        !/^[\w-]+$/.test(value)) throw new ProtocolError();
    const raw = atob(value.replaceAll('-', '+').replaceAll('_', '/'));
    const bytes = Uint8Array.from(raw, c => c.charCodeAt(0));
    if (bytes.length !== size || encode(bytes) !== value) throw new ProtocolError();
    return bytes;
  }

  function nonce(counter) {
    if (counter >= 2 ** 32) throw new ProtocolError();
    const iv = new Uint8Array(12);
    new DataView(iv.buffer).setUint32(8, counter);
    return iv;
  }

  async function derive(id, secret, client, challenge) {
    decode(id, 16);
    if (secret.length !== 32 || client.length !== 16 || challenge.length !== 32) throw new ProtocolError();
    const salt = new Uint8Array(48);
    salt.set(client);
    salt.set(challenge, 16);
    const master = await crypto.subtle.importKey('raw', secret, 'HKDF', false, ['deriveKey']);
    async function direction(name, usage) {
      const info = new TextEncoder().encode('Emocio/v1/' + id + '/' + name);
      const key = await crypto.subtle.deriveKey({ name: 'HKDF', hash: 'SHA-256', salt, info }, master,
        { name: 'AES-GCM', length: 256 }, false, [usage]);
      return { key, additionalData: info };
    }
    const input = await direction('input', 'encrypt');
    const output = await direction('output', 'decrypt');
    let sent = 0, received = 0;
    return {
      async seal(kind, payload) {
        if (payload.length > maxPayload) throw new ProtocolError();
        const plain = new Uint8Array(1 + payload.length);
        plain[0] = kind;
        plain.set(payload, 1);
        const iv = nonce(sent++);
        const encrypted = await crypto.subtle.encrypt({
          name: 'AES-GCM', iv, additionalData: input.additionalData,
        }, input.key, plain);
        const packet = new Uint8Array(12 + encrypted.byteLength);
        packet.set(iv);
        packet.set(new Uint8Array(encrypted), 12);
        return packet;
      },
      async open(packet) {
        const iv = nonce(received++);
        if (packet.length < 29 || packet.length > maxPacket ||
            !iv.every((byte, i) => byte === packet[i])) throw new ProtocolError();
        try {
          const plain = await crypto.subtle.decrypt({
            name: 'AES-GCM', iv, additionalData: output.additionalData,
          }, output.key, packet.subarray(12));
          return new Uint8Array(plain);
        } catch {
          throw new ProtocolError();
        }
      },
    };
  }

  return { derive, encode, decode, maxPacket, maxPayload, ProtocolError };
})();
