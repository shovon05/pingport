package com.shovon05.pingport.network;

import com.shovon05.pingport.protocol.FrameCodec;
import com.shovon05.pingport.protocol.ProtocolKeys;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Single-connection-at-a-time TCP server with 3-second read timeout.
 */
public final class TcpSyncServer {
    public interface FrameHandler {
        byte[] handleFrame(byte[] frameData, String remoteHostAddress);
    }

    private final int port;
    private final FrameHandler frameHandler;
    private volatile boolean isRunning;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public TcpSyncServer(int port, FrameHandler frameHandler) {
        this.port = port;
        this.frameHandler = frameHandler;
    }

    public synchronized void start() throws IOException {
        if (isRunning) {
            return;
        }
        serverSocket = new ServerSocket(port);
        isRunning = true;
        acceptThread = new Thread(this::acceptLoop, "pingport-tcp-server");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        isRunning = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // Closing wakes accept().
            }
            serverSocket = null;
        }
    }

    private void acceptLoop() {
        while (isRunning) {
            Socket client = null;
            try {
                ServerSocket currentSocket = serverSocket;
                if (currentSocket == null) {
                    break;
                }
                client = currentSocket.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(1000);
                byte[] frameData = FrameCodec.readFrameFromStream(client.getInputStream());
                String remoteAddress = client.getInetAddress() != null
                        ? client.getInetAddress().getHostAddress()
                        : null;
                byte[] responseFrame = frameHandler.handleFrame(frameData, remoteAddress);
                if (responseFrame != null) {
                    OutputStream outputStream = client.getOutputStream();
                    outputStream.write(responseFrame);
                    outputStream.flush();
                }
            } catch (Exception ignored) {
                // Close silently on timeout, oversized length, or malformed input.
            } finally {
                if (client != null) {
                    try {
                        client.close();
                    } catch (IOException ignored) {
                        // Nothing to do.
                    }
                }
            }
        }
    }
}
