package ru.obdpanel;

import java.net.InetSocketAddress;
import java.net.Socket;

/** Wi-Fi адаптер ELM327: обычный TCP-сокет (как правило 192.168.0.10:35000). */
public class WifiTransport extends StreamTransport {
    private final String host;
    private final int port;
    private Socket socket;

    public WifiTransport(String host, int port) {
        this.host = host;
        this.port = port;
    }

    @Override
    public void open() throws Exception {
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(host, port), 5000);
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    @Override
    public void close() {
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
        in = null;
        out = null;
    }

    @Override
    public String name() {
        return "Wi-Fi " + host + ":" + port;
    }
}
