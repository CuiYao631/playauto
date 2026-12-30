package cn.autoplay.replacement;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;

public final class ProtocolFrame {
    public static final int HEADER_SIZE = 16;
    public static final int LEGACY_MAGIC = 0x55AA55AA;
    public static final int CRYPT_MAGIC = 0x55BB55BB;

    private ProtocolFrame() {
    }

    public static byte[] encodeLegacy(int command, byte[] payload) {
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        return encodeWithMagic(command, payload, LEGACY_MAGIC);
    }

    public static byte[] encode(int command, byte[] payload, boolean crypt, int nonce) throws IOException {
        if (!crypt || payload.length == 0 || command == 6 || command == 7) return encodeLegacy(command, payload);
        return encodeWithMagic(command, transform(Cipher.ENCRYPT_MODE, payload, nonce), CRYPT_MAGIC);
    }

    public static byte[] decodePayload(Header header, byte[] payload, int nonce) throws IOException {
        // Android 5.1's cipher provider may return null for empty input.
        if (payload.length == 0) return payload;
        return header.isCryptFrame() ? transform(Cipher.DECRYPT_MODE, payload, nonce) : payload.clone();
    }

    private static byte[] transform(int mode, byte[] payload, int nonce) throws IOException {
        try {
            return payloadCipher(mode, nonce).doFinal(payload);
        } catch (GeneralSecurityException exception) {
            throw new IOException("USB 协议加解密失败", exception);
        }
    }

    static Cipher payloadCipher(int mode, int nonce) throws IOException {
        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) "SkBRDy3gmrw1ieH0".charAt((nonce + i) & 15);
        }
        byte[] iv = new byte[16];
        iv[1] = (byte) nonce;
        iv[4] = (byte) (nonce >>> 8);
        iv[9] = (byte) (nonce >>> 16);
        iv[12] = (byte) (nonce >>> 24);
        try {
            Cipher cipher = Cipher.getInstance("AES/CFB/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher;
        } catch (GeneralSecurityException exception) {
            throw new IOException("USB 协议加解密失败", exception);
        }
    }

    private static byte[] encodeWithMagic(int command, byte[] payload, int magic) {
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        ByteBuffer frame = ByteBuffer.allocate(HEADER_SIZE + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        putHeader(frame, magic, payload.length, command);
        frame.put(payload);
        return frame.array();
    }

    static byte[] streamHeader(int command, int length, boolean encrypted) {
        ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        putHeader(header, encrypted ? CRYPT_MAGIC : LEGACY_MAGIC, length, command);
        return header.array();
    }

    private static void putHeader(ByteBuffer frame, int magic, int length, int command) {
        frame.putInt(magic).putInt(length).putInt(command).putInt(~command);
    }

    public static Header decodeHeader(byte[] bytes, int offset, int maximumPayloadLength) throws IOException {
        if (bytes == null || offset < 0 || maximumPayloadLength < 0
                || offset > bytes.length - HEADER_SIZE) {
            throw new IOException("Incomplete protocol header");
        }

        ByteBuffer header = ByteBuffer.wrap(bytes, offset, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        int magic = header.getInt();
        int payloadLength = header.getInt();
        int command = header.getInt();
        int commandCheck = header.getInt();

        if (magic != LEGACY_MAGIC && magic != CRYPT_MAGIC) {
            throw new IOException(String.format("Unknown protocol magic: 0x%08X", magic));
        }
        if (payloadLength < 0 || payloadLength > maximumPayloadLength) {
            throw new IOException("Protocol payload length is out of range: " + payloadLength);
        }
        if (commandCheck != ~command) {
            throw new IOException("Protocol command check does not match");
        }

        return new Header(magic, payloadLength, command);
    }

    public static final class Header {
        private final int magic;
        private final int payloadLength;
        private final int command;

        private Header(int magic, int payloadLength, int command) {
            this.magic = magic;
            this.payloadLength = payloadLength;
            this.command = command;
        }

        public int getMagic() {
            return magic;
        }

        public int getPayloadLength() {
            return payloadLength;
        }

        public int getCommand() {
            return command;
        }

        public boolean isCryptFrame() {
            return magic == CRYPT_MAGIC;
        }
    }
}
