package com.shovon05.pingport.network;

import com.shovon05.pingport.protocol.FrameCodec;
import com.shovon05.pingport.protocol.ProtocolKeys;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Short-lived TCP client: connects, sends one frame, reads one ack frame, closes.
 */
public final class TcpSyncClient {
    private TcpSyncClient() {}

    public static byte[] exchange(String host, int port, byte[] outgoingFrame) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), ProtocolKeys.READ_TIMEOUT_MILLISECONDS);
            socket.setSoTimeout(ProtocolKeys.READ_TIMEOUT_MILLISECONDS);
            socket.setTcpNoDelay(true);
            OutputStream outputStream = socket.getOutputStream();
            outputStream.write(outgoingFrame);
            outputStream.flush();
            return FrameCodec.readFrameFromStream(socket.getInputStream());
        } catch (Exception exception) {
            return null;
        }
    }
}
