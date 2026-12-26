import 'dart:typed_data';

import 'package:cryptography/cryptography.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:micowireless_mobile/stream_protocol.dart';

void main() {
  test('derivePairingKey rejects short codes and trims whitespace', () async {
    await expectLater(
      () => derivePairingKey('12345'),
      throwsA(isA<ArgumentError>()),
    );

    final keyA = await derivePairingKey('ABCDEF12');
    final keyB = await derivePairingKey('  ABCDEF12  ');
    final bytesA = await keyA.extractBytes();
    final bytesB = await keyB.extractBytes();

    expect(bytesA.length, 32);
    expect(bytesA, equals(bytesB));
  });

  test('buildAudioPacket encodes unencrypted MOW2 header and PCM payload', () async {
    final pcm = Uint8List.fromList([0x01, 0x02, 0x03, 0x04, 0xFE, 0xFF]);
    final packet = await buildAudioPacket(
      sequence: 7,
      sessionId: 0x0102030405060708,
      sampleRate: 48000,
      channels: 1,
      pcm16Payload: pcm,
      secureMode: false,
    );

    expect(packet.length, 28 + pcm.length);
    expect(packet.sublist(0, 4), equals([0x4D, 0x4F, 0x57, 0x32]));

    final header = ByteData.sublistView(packet, 0, 28);
    expect(header.getUint8(4), 2);
    expect(header.getUint8(5), 0x00);
    expect(header.getUint16(6, Endian.little), pcm.length);
    expect(header.getUint32(8, Endian.little), 7);
    expect(header.getUint64(12, Endian.little), 0x0102030405060708);
    expect(header.getUint32(20, Endian.little), 48000);
    expect(header.getUint16(24, Endian.little), 1);
    expect(header.getUint16(26, Endian.little), 1);
    expect(packet.sublist(28), equals(pcm));
  });

  test('buildAudioPacket encrypts payload with ChaCha20-Poly1305 and AAD header', () async {
    final key = await derivePairingKey('ABCDEF12');
    final pcm = Uint8List.fromList([0x10, 0x00, 0xF0, 0xFF, 0x34, 0x12]);
    const sequence = 9;
    const sessionId = 500;

    final packet = await buildAudioPacket(
      sequence: sequence,
      sessionId: sessionId,
      sampleRate: 48000,
      channels: 2,
      pcm16Payload: pcm,
      secureMode: true,
      pairingKey: key,
    );

    expect(packet.length, 28 + pcm.length + 16);
    final headerBytes = packet.sublist(0, 28);
    final header = ByteData.sublistView(packet, 0, 28);
    expect(header.getUint8(5), 0x01);
    expect(header.getUint16(6, Endian.little), pcm.length + 16);
    expect(header.getUint16(24, Endian.little), 2);

    final encryptedPayload = packet.sublist(28);
    final cipherText = encryptedPayload.sublist(0, encryptedPayload.length - 16);
    final macBytes = encryptedPayload.sublist(encryptedPayload.length - 16);

    final nonce = Uint8List(12);
    final nonceData = ByteData.sublistView(nonce);
    nonceData.setUint64(0, sessionId, Endian.little);
    nonceData.setUint32(8, sequence, Endian.little);

    final cipher = Chacha20.poly1305Aead();
    final clearText = await cipher.decrypt(
      SecretBox(cipherText, nonce: nonce, mac: Mac(macBytes)),
      secretKey: key,
      aad: headerBytes,
    );
    expect(Uint8List.fromList(clearText), equals(pcm));
  });

  test('buildAudioPacket rejects secure mode without pairing key', () async {
    final pcm = Uint8List.fromList([0x00, 0x00]);
    await expectLater(
      () => buildAudioPacket(
        sequence: 1,
        sessionId: 1,
        sampleRate: 48000,
        channels: 1,
        pcm16Payload: pcm,
        secureMode: true,
      ),
      throwsA(isA<ArgumentError>()),
    );
  });
}
