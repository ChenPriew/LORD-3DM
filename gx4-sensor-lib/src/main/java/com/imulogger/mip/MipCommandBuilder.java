package com.imulogger.mip;

import java.io.ByteArrayOutputStream;

/**
 * Builds outgoing MIP command packets. Ports sendMipCommand()/sendResume()
 * from main.js. Packet shape is the same as incoming packets:
 *   [0x75][0x65][descSet][payloadLen][payload...][ck1][ck2]
 */
public final class MipCommandBuilder {

    private MipCommandBuilder() {}

    /** Builds a full MIP packet from a descriptor set and one or more pre-built field blocks. */
    public static byte[] buildPacket(int descSet, byte[]... fields) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (byte[] f : fields) payload.writeBytes(f);
        byte[] payloadBytes = payload.toByteArray();

        ByteArrayOutputStream header = new ByteArrayOutputStream();
        header.write(0x75);
        header.write(0x65);
        header.write(descSet);
        header.write(payloadBytes.length);

        ByteArrayOutputStream toChecksum = new ByteArrayOutputStream();
        toChecksum.writeBytes(header.toByteArray());
        toChecksum.writeBytes(payloadBytes);

        int[] ck = MipParser.fletcherChecksum(toChecksum.toByteArray());

        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.writeBytes(toChecksum.toByteArray());
        packet.write(ck[0]);
        packet.write(ck[1]);
        return packet.toByteArray();
    }

    /** Resume command: descSet=0x01, field [len=2, fieldDesc=0x06]. Takes device out of Idle. */
    public static byte[] resumeCommand() {
        return buildPacket(0x01, new byte[]{0x02, 0x06});
    }

    /**
     * Set IMU Message Format (descSet=0x0C, fieldDesc=0x08): requests accel(0x04),
     * gyro(0x05), Euler(0x0C) at the given decimation. NOTE: the 3DM-GX4-15 has no
     * onboard magnetometer, so 0x06 must NOT be requested (matches main.js comment).
     */
    public static byte[] setImuMessageFormatCommand(int decimation) {
        int dec = Math.max(1, decimation);
        int decHi = (dec >> 8) & 0xFF;
        int decLo = dec & 0xFF;
        int[] descriptors = {0x04, 0x05, 0x0C};

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(0x01);              // function = Write
        data.write(descriptors.length); // descCount
        for (int d : descriptors) {
            data.write(d);
            data.write(decHi);
            data.write(decLo);
        }
        byte[] dataBytes = data.toByteArray();
        int fieldLen = 2 + dataBytes.length; // len byte + fieldDesc byte + data

        ByteArrayOutputStream field = new ByteArrayOutputStream();
        field.write(fieldLen);
        field.write(0x08);
        field.writeBytes(dataBytes);
        return buildPacket(0x0C, field.toByteArray());
    }

    /**
     * Enable Continuous Data Stream (descSet=0x0C, fieldDesc=0x11):
     * [len=5, fieldDesc=0x11, function=0x01(Write), stream=0x01(IMU), enable=0x01].
     */
    public static byte[] enableImuStreamCommand() {
        return buildPacket(0x0C, new byte[]{0x05, 0x11, 0x01, 0x01, 0x01});
    }
}
