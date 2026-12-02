package ru.obdpanel;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.util.UUID;

/** Обычный (классический) Bluetooth-адаптер ELM327, профиль последовательного порта SPP. */
@SuppressLint("MissingPermission")
public class BtTransport extends StreamTransport {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final BluetoothDevice device;
    private BluetoothSocket socket;

    public BtTransport(BluetoothDevice device) {
        this.device = device;
    }

    @Override
    public void open() throws Exception {
        try {
            BluetoothAdapter.getDefaultAdapter().cancelDiscovery();
        } catch (Exception ignored) {
        }
        try {
            socket = device.createRfcommSocketToServiceRecord(SPP);
            socket.connect();
        } catch (IOException first) {
            closeSocket();
            try {
                socket = device.createInsecureRfcommSocketToServiceRecord(SPP);
                socket.connect();
            } catch (IOException second) {
                closeSocket();
                throw new IOException("Bluetooth-адаптер не отвечает");
            }
        }
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    private void closeSocket() {
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
        socket = null;
    }

    @Override
    public void close() {
        closeSocket();
        in = null;
        out = null;
    }

    @Override
    public String name() {
        String n = null;
        try {
            n = device.getName();
        } catch (Exception ignored) {
        }
        return "Bluetooth " + (n != null ? n : device.getAddress());
    }
}
